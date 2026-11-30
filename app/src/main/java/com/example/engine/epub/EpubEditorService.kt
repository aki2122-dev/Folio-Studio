package com.example.engine.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.util.UUID

enum class EpubFileGroup(val label: String) {
    TEXT("Text Chapters"),
    STYLES("Stylesheets"),
    FONTS("Fonts"),
    IMAGES("Images"),
    NAVIGATION("Navigation / ToC"),
    METADATA("Package Metadata"),
    OTHER("Other")
}

data class EpubArchiveFile(
    val relativePath: String,
    val displayName: String,
    val group: EpubFileGroup,
    val sizeBytes: Long,
    val isEditableText: Boolean,
    val isCoverImage: Boolean = false,
    val isActiveToc: Boolean = false
)

data class ReaderChapter(
    val index: Int,
    val title: String,
    val relativePath: String,
    val wordCount: Int
)

enum class FindMode(val label: String) {
    NORMAL("Normal"),
    WHOLE_WORD("Whole Word"),
    REGEX("Regex")
}

enum class FindScope(val label: String) {
    CURRENT_FILE("Current File"),
    ALL_TEXT("All Text (XHTML)"),
    ALL_STYLES("All Style (CSS)"),
    ALL_BOOK("All Book Files")
}

data class SearchMatchSnippet(
    val relativePath: String,
    val lineNumber: Int,
    val startOffset: Int,
    val endOffset: Int,
    val snippet: String
)

data class ReplaceResult(
    val filesModified: Int,
    val replacementsMade: Int,
    val undoSnapshots: Map<String, String>
)

enum class DiagnosticSeverity { ERROR, WARNING, INFO }

enum class QuickFixKind {
    NONE,
    ADD_MISSING_ALT,
    REMOVE_UNUSED_CSS,
    REGISTER_MISSING_MANIFEST
}

data class BookDiagnostic(
    val id: String,
    val severity: DiagnosticSeverity,
    val relativePath: String,
    val lineNumber: Int?,
    val columnNumber: Int?,
    val title: String,
    val detail: String,
    val quickFixKind: QuickFixKind = QuickFixKind.NONE,
    val quickFixPayload: String? = null
)

data class InlineTocInsertResult(
    val alreadyExists: Boolean,
    val updatedContent: String,
    val newCursorOffset: Int
)

private data class XmlValidationFailure(
    val message: String,
    val lineNumber: Int?,
    val columnNumber: Int?
)

/**
 * Calibre-grade EPUB editing & reader index operations:
 * - File tree indexing with active cover & ToC markers
 * - External asset injection (fonts, images, CSS, chapters) with auto content.opf registration
 * - Set / Revoke Cover (EPUB 2 + EPUB 3) & Set / Revoke Table of Contents & Delete File
 * - Apply CSS to All Spine Chapters (duplicate-safe)
 * - Body-safe Inline ToC insertion with duplicate detection & replace support
 * - Multi-scope Find & Replace (Normal, Whole Word, Regex) with Undo snapshots
 * - Linear-time Check Book validator (strict XmlPullParser + DOM line/column errors, OPF integrity, broken href/src, missing alt, unused CSS)
 */
class EpubEditorService(
    private val context: Context,
    private val epubEngine: EpubEngine
) {

    suspend fun listArchiveFiles(
        workspaceDir: File,
        opfRelativePath: String
    ): List<EpubArchiveFile> = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        val opfContent = if (opfFile.exists()) opfFile.readText(Charsets.UTF_8) else ""
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")

        val meta = epubEngine.inspectWorkspace(workspaceDir)
        val activeCoverRel = meta.coverRelativePath
        val activeTocRel = resolveActiveTocRelativePath(opfContent, opfDirRel)

        val canonicalRoot = workspaceDir.canonicalPath
        workspaceDir.walkTopDown()
            .filter { it.isFile }
            .mapNotNull { file ->
                val rel = file.canonicalPath
                    .removePrefix(canonicalRoot)
                    .trimStart(File.separatorChar)
                    .replace(File.separatorChar, '/')
                if (rel == "mimetype" || rel.startsWith("META-INF/")) return@mapNotNull null
                val ext = file.extension.lowercase()
                val group = when {
                    rel.equals(opfRelativePath, ignoreCase = true) || ext == "opf" -> EpubFileGroup.METADATA
                    ext == "ncx" || (activeTocRel != null && rel.equals(activeTocRel, ignoreCase = true)) || file.name.lowercase().startsWith("nav.") -> EpubFileGroup.NAVIGATION
                    ext in setOf("xhtml", "html", "htm", "xml") -> EpubFileGroup.TEXT
                    ext == "css" -> EpubFileGroup.STYLES
                    ext in setOf("ttf", "otf", "woff", "woff2") -> EpubFileGroup.FONTS
                    ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg") -> EpubFileGroup.IMAGES
                    else -> EpubFileGroup.OTHER
                }
                val editable = group in setOf(
                    EpubFileGroup.TEXT,
                    EpubFileGroup.STYLES,
                    EpubFileGroup.METADATA,
                    EpubFileGroup.NAVIGATION
                ) || ext == "svg"
                EpubArchiveFile(
                    relativePath = rel,
                    displayName = file.name,
                    group = group,
                    sizeBytes = file.length(),
                    isEditableText = editable,
                    isCoverImage = activeCoverRel != null && rel.equals(activeCoverRel, ignoreCase = true),
                    isActiveToc = activeTocRel != null && rel.equals(activeTocRel, ignoreCase = true)
                )
            }
            .sortedWith(compareBy<EpubArchiveFile> { it.group.ordinal }.thenBy { it.relativePath })
            .toList()
    }

    /**
     * Extracts ordered spine chapters with human-readable titles for the EPUB Reader.
     */
    suspend fun extractChapterList(
        workspaceDir: File,
        opfRelativePath: String
    ): List<ReaderChapter> = withContext(Dispatchers.IO) {
        val spinePaths = getSpineChapterPaths(workspaceDir, opfRelativePath)
        val navTitles = parseNavTitleMap(workspaceDir, opfRelativePath)
        val headingRegex = Regex("""<h[1-3]\b[^>]*>(.*?)</h[1-3]>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val titleTagRegex = Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        spinePaths.mapIndexedNotNull { idx, rel ->
            val f = runCatching { EpubEngine.safeResolve(workspaceDir, rel) }.getOrNull()
            if (f == null || !f.exists()) return@mapIndexedNotNull null
            val text = f.readText(Charsets.UTF_8)
            val fromNav = navTitles[rel]
            val fromHeading = headingRegex.find(text)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
                ?.takeIf { it.isNotBlank() }
            val fromTitle = titleTagRegex.find(text)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            val fallbackName = f.nameWithoutExtension.replace('_', ' ').replace('-', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

            val words = text.replace(Regex("<[^>]+>"), " ").trim()
                .split(Regex("\\s+")).count { it.isNotBlank() }

            ReaderChapter(
                index = idx,
                title = fromNav ?: fromHeading ?: fromTitle ?: fallbackName,
                relativePath = rel,
                wordCount = words
            )
        }
    }

    private fun parseNavTitleMap(workspaceDir: File, opfRelativePath: String): Map<String, String> {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return emptyMap()
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")
        val activeToc = resolveActiveTocRelativePath(opfFile.readText(Charsets.UTF_8), opfDirRel)
            ?: return emptyMap()
        val tocFile = runCatching { EpubEngine.safeResolve(workspaceDir, activeToc) }.getOrNull()
            ?: return emptyMap()
        if (!tocFile.exists()) return emptyMap()

        val tocDirRel = activeToc.substringBeforeLast('/', "")
        val tocText = tocFile.readText(Charsets.UTF_8)
        val result = mutableMapOf<String, String>()

        if (activeToc.endsWith(".ncx", ignoreCase = true)) {
            val navPointRegex = Regex(
                """<navLabel>\s*<text>(.*?)</text>\s*</navLabel>\s*<content\b[^>]*src\s*=\s*["']([^"']+)["']""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            for (m in navPointRegex.findAll(tocText)) {
                val label = m.groupValues[1].replace(Regex("<[^>]+>"), "").trim()
                val resolved = EpubEngine.combineRelativePath(tocDirRel, m.groupValues[2])
                if (label.isNotBlank() && !result.containsKey(resolved)) {
                    result[resolved] = label
                }
            }
        } else {
            val linkRegex = Regex(
                """<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            for (m in linkRegex.findAll(tocText)) {
                val href = m.groupValues[1]
                val label = m.groupValues[2].replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()
                val resolved = EpubEngine.combineRelativePath(tocDirRel, href)
                if (label.isNotBlank() && !result.containsKey(resolved)) {
                    result[resolved] = label
                }
            }
        }
        return result
    }

    private fun resolveActiveTocRelativePath(opfContent: String, opfDirRel: String): String? {
        val itemTags = Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfContent)
        for (m in itemTags) {
            val tag = m.value
            val props = extractAttr(tag, "properties").orEmpty()
            if (props.split(Regex("\\s+")).any { it == "nav" }) {
                val href = extractAttr(tag, "href")
                if (!href.isNullOrBlank()) return EpubEngine.combineRelativePath(opfDirRel, href)
            }
        }
        val spineTocId = Regex("""<spine\b[^>]*\btoc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(opfContent)?.groupValues?.get(1)
        if (!spineTocId.isNullOrBlank()) {
            for (m in Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfContent)) {
                val tag = m.value
                if (extractAttr(tag, "id") == spineTocId) {
                    val href = extractAttr(tag, "href")
                    if (!href.isNullOrBlank()) return EpubEngine.combineRelativePath(opfDirRel, href)
                }
            }
        }
        return null
    }

    /**
     * Imports external assets (fonts, images, CSS, XHTML chapters) via SAF URIs
     * into the unpacked workspace and registers valid manifest/spine entries in content.opf.
     */
    suspend fun importExternalAssets(
        workspaceDir: File,
        opfRelativePath: String,
        uris: List<Uri>
    ): List<String> = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")
        val importedPaths = mutableListOf<String>()

        var opfText = if (opfFile.exists()) opfFile.readText(Charsets.UTF_8) else ""

        for (uri in uris) {
            val rawName = queryDisplayName(uri) ?: "asset_${UUID.randomUUID().toString().take(6)}"
            val cleanName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val ext = cleanName.substringAfterLast('.', "").lowercase()
            val (subdir, mediaType, addToSpine) = when (ext) {
                "ttf" -> Triple("Fonts", "font/ttf", false)
                "otf" -> Triple("Fonts", "font/otf", false)
                "woff" -> Triple("Fonts", "font/woff", false)
                "woff2" -> Triple("Fonts", "font/woff2", false)
                "css" -> Triple("Styles", "text/css", false)
                "jpg", "jpeg" -> Triple("Images", "image/jpeg", false)
                "png" -> Triple("Images", "image/png", false)
                "webp" -> Triple("Images", "image/webp", false)
                "gif" -> Triple("Images", "image/gif", false)
                "svg" -> Triple("Images", "image/svg+xml", false)
                "xhtml", "html", "htm" -> Triple("Text", "application/xhtml+xml", true)
                "ncx" -> Triple("", "application/x-dtbncx+xml", false)
                else -> Triple("Misc", "application/octet-stream", false)
            }

            val relFromOpf = if (subdir.isBlank()) cleanName else "$subdir/$cleanName"
            val fullRel = EpubEngine.combineRelativePath(opfDirRel, relFromOpf)
            val targetFile = EpubEngine.safeResolve(workspaceDir, fullRel)
            targetFile.parentFile?.mkdirs()

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output -> input.copyTo(output) }
            } ?: continue

            importedPaths += fullRel

            if (opfText.isNotBlank() && !opfText.contains("""href="$relFromOpf"""")) {
                val safeId = "asset_${cleanName.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_${UUID.randomUUID().toString().take(4)}"
                val manifestLine = """    <item id="$safeId" href="$relFromOpf" media-type="$mediaType"/>"""
                opfText = opfText.replace("</manifest>", "$manifestLine\n  </manifest>")
                if (addToSpine) {
                    val spineLine = """    <itemref idref="$safeId"/>"""
                    opfText = opfText.replace("</spine>", "$spineLine\n  </spine>")
                }
            }
        }

        if (importedPaths.isNotEmpty() && opfFile.exists()) {
            opfFile.writeText(opfText, Charsets.UTF_8)
        }
        importedPaths
    }

    /**
     * Marks an image inside the archive as the active book cover in BOTH EPUB 2
     * (<meta name="cover" .../>) and EPUB 3 (properties="cover-image") formats,
     * and regenerates the downsampled library cover thumbnail.
     */
    suspend fun setAsCover(
        workspaceDir: File,
        opfRelativePath: String,
        imageRelativePath: String,
        bookId: String
    ): String? = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return@withContext null
        var opf = opfFile.readText(Charsets.UTF_8)
        val hrefRel = EpubEngine.computeRelativeHref(opfRelativePath, imageRelativePath)

        // Strip previous cover-image property from any item
        opf = stripTokenFromPropertiesAttr(opf, "cover-image")

        val matchedTag = findManifestItemTagByHref(opf, opfRelativePath, imageRelativePath)
        val itemId: String
        if (matchedTag != null) {
            itemId = extractAttr(matchedTag, "id") ?: "cover-image"
            val updatedTag = addTokenToItemProperties(matchedTag, "cover-image")
            opf = opf.replace(matchedTag, updatedTag)
        } else {
            itemId = "cover-image-${UUID.randomUUID().toString().take(4)}"
            val ext = imageRelativePath.substringAfterLast('.', "").lowercase()
            val mime = when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                else -> "image/jpeg"
            }
            val newItem = """    <item id="$itemId" href="$hrefRel" media-type="$mime" properties="cover-image"/>"""
            opf = opf.replace("</manifest>", "$newItem\n  </manifest>")
        }

        val metaCoverRegex = Regex("""<meta\b[^>]*\bname\s*=\s*["']cover["'][^>]*(?:/>|>.*?</meta>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val newMetaTag = """<meta name="cover" content="$itemId"/>"""
        opf = if (metaCoverRegex.containsMatchIn(opf)) {
            opf.replace(metaCoverRegex, newMetaTag)
        } else {
            opf.replace("</metadata>", "    $newMetaTag\n  </metadata>")
        }

        opfFile.writeText(opf, Charsets.UTF_8)
        val imageFile = EpubEngine.safeResolve(workspaceDir, imageRelativePath)
        epubEngine.extractDownsampledCover(imageFile, bookId)
    }

    /**
     * Revokes the active cover designation from content.opf and removes the cached thumbnail.
     */
    suspend fun revokeCover(
        workspaceDir: File,
        opfRelativePath: String,
        bookId: String
    ): Boolean = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return@withContext false
        var opf = opfFile.readText(Charsets.UTF_8)
        opf = stripTokenFromPropertiesAttr(opf, "cover-image")
        opf = opf.replace(
            Regex("""[ \t]*<meta\b[^>]*\bname\s*=\s*["']cover["'][^>]*(?:/>|>.*?</meta>)\s*\n?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            "\n"
        )
        opfFile.writeText(opf, Charsets.UTF_8)
        epubEngine.getCoverFile(bookId).delete()
        true
    }

    /**
     * Binds any .xhtml or .ncx file as the active Table of Contents navigation document in content.opf.
     */
    suspend fun setAsTableOfContents(
        workspaceDir: File,
        opfRelativePath: String,
        targetRelativePath: String
    ): Boolean = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return@withContext false
        var opf = opfFile.readText(Charsets.UTF_8)
        val hrefRel = EpubEngine.computeRelativeHref(opfRelativePath, targetRelativePath)
        val isNcx = targetRelativePath.endsWith(".ncx", ignoreCase = true)

        val matchedTag = findManifestItemTagByHref(opf, opfRelativePath, targetRelativePath)
        val itemId: String

        if (isNcx) {
            itemId = matchedTag?.let { extractAttr(it, "id") } ?: "ncx"
            if (matchedTag == null) {
                opf = opf.replace(
                    "</manifest>",
                    """    <item id="$itemId" href="$hrefRel" media-type="application/x-dtbncx+xml"/>""" + "\n  </manifest>"
                )
            }
            opf = if (Regex("""<spine\b[^>]*\btoc\s*=\s*["'][^"']*["']""", RegexOption.IGNORE_CASE).containsMatchIn(opf)) {
                opf.replace(Regex("""(<spine\b[^>]*\btoc\s*=\s*["'])[^"']*(["'])""", RegexOption.IGNORE_CASE), "$1$itemId$2")
            } else {
                opf.replaceFirst("<spine", """<spine toc="$itemId"""")
            }
        } else {
            opf = stripTokenFromPropertiesAttr(opf, "nav")
            if (matchedTag != null) {
                // Refetch matchedTag after stripping nav
                val currentTag = findManifestItemTagByHref(opf, opfRelativePath, targetRelativePath) ?: matchedTag
                val updatedTag = addTokenToItemProperties(currentTag, "nav")
                opf = opf.replace(currentTag, updatedTag)
            } else {
                itemId = "nav-${UUID.randomUUID().toString().take(4)}"
                opf = opf.replace(
                    "</manifest>",
                    """    <item id="$itemId" href="$hrefRel" media-type="application/xhtml+xml" properties="nav"/>""" + "\n  </manifest>"
                )
            }
        }

        opfFile.writeText(opf, Charsets.UTF_8)
        true
    }

    /**
     * Revokes the active Table of Contents designation from the given .xhtml or .ncx item.
     */
    suspend fun revokeTableOfContents(
        workspaceDir: File,
        opfRelativePath: String,
        targetRelativePath: String
    ): Boolean = withContext(Dispatchers.IO) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return@withContext false
        var opf = opfFile.readText(Charsets.UTF_8)
        val isNcx = targetRelativePath.endsWith(".ncx", ignoreCase = true)

        if (isNcx) {
            val matchedTag = findManifestItemTagByHref(opf, opfRelativePath, targetRelativePath)
            val id = matchedTag?.let { extractAttr(it, "id") }
            if (id != null) {
                opf = opf.replace(Regex("""(<spine\b[^>]*?)\s+\btoc\s*=\s*["']${Regex.escape(id)}["']""", RegexOption.IGNORE_CASE), "$1")
            } else {
                opf = opf.replace(Regex("""(<spine\b[^>]*?)\s+\btoc\s*=\s*["'][^"']*["']""", RegexOption.IGNORE_CASE), "$1")
            }
        } else {
            opf = stripTokenFromPropertiesAttr(opf, "nav")
        }

        opfFile.writeText(opf, Charsets.UTF_8)
        true
    }

    /**
     * Safely deletes an archive file from the unpacked workspace and removes its
     * <item>, <itemref>, cover/toc references from content.opf.
     */
    suspend fun deleteArchiveFile(
        workspaceDir: File,
        opfRelativePath: String,
        targetRelativePath: String,
        bookId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (targetRelativePath.equals(opfRelativePath, ignoreCase = true) ||
            targetRelativePath.equals("META-INF/container.xml", ignoreCase = true) ||
            targetRelativePath.equals("mimetype", ignoreCase = true)
        ) {
            return@withContext Result.failure(IllegalArgumentException("Cannot delete core EPUB package file '$targetRelativePath'."))
        }

        val targetFile = runCatching { EpubEngine.safeResolve(workspaceDir, targetRelativePath) }.getOrNull()
            ?: return@withContext Result.failure(SecurityException("Invalid path."))

        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (opfFile.exists()) {
            var opf = opfFile.readText(Charsets.UTF_8)
            val matchedTag = findManifestItemTagByHref(opf, opfRelativePath, targetRelativePath)
            val itemId = matchedTag?.let { extractAttr(it, "id") }

            if (matchedTag != null) {
                // Remove self-closing or paired item tag
                val escapedTag = Regex.escape(matchedTag)
                opf = opf.replace(Regex("""[ \t]*$escapedTag(?:\s*</item>)?[ \t]*\n?""", RegexOption.IGNORE_CASE), "")
            }

            if (!itemId.isNullOrBlank()) {
                opf = opf.replace(
                    Regex("""[ \t]*<itemref\b[^>]*\bidref\s*=\s*["']${Regex.escape(itemId)}["'][^>]*(?:/>|>.*?</itemref>)[ \t]*\n?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
                    ""
                )
                opf = opf.replace(
                    Regex("""[ \t]*<meta\b[^>]*\bname\s*=\s*["']cover["'][^>]*\bcontent\s*=\s*["']${Regex.escape(itemId)}["'][^>]*(?:/>|>.*?</meta>)[ \t]*\n?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
                    ""
                )
                opf = opf.replace(
                    Regex("""(<spine\b[^>]*?)\s+\btoc\s*=\s*["']${Regex.escape(itemId)}["']""", RegexOption.IGNORE_CASE),
                    "$1"
                )
                if (matchedTag != null && extractAttr(matchedTag, "properties")?.contains("cover-image") == true) {
                    epubEngine.getCoverFile(bookId).delete()
                }
            }
            opfFile.writeText(opf, Charsets.UTF_8)
        }

        val deleted = if (targetFile.exists()) targetFile.delete() else true
        Result.success(deleted)
    }

    /**
     * Safely injects <link rel="stylesheet" type="text/css" href="..."/> into <head>
     * of every spine XHTML file without creating duplicates.
     */
    suspend fun applyCssToAllChapters(
        workspaceDir: File,
        opfRelativePath: String,
        cssRelativePath: String
    ): Int = withContext(Dispatchers.IO) {
        val spineChapters = getSpineChapterPaths(workspaceDir, opfRelativePath)
        var updatedCount = 0

        for (chapterRel in spineChapters) {
            val chapterFile = runCatching { EpubEngine.safeResolve(workspaceDir, chapterRel) }.getOrNull()
                ?: continue
            if (!chapterFile.exists()) continue
            val content = chapterFile.readText(Charsets.UTF_8)
            val relativeCssHref = EpubEngine.computeRelativeHref(chapterRel, cssRelativePath)

            val alreadyLinked = Regex(
                """<link\b[^>]*rel\s*=\s*["']stylesheet["'][^>]*href\s*=\s*["'][^"']*${Regex.escape(relativeCssHref)}["'][^>]*>""",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(content)
            if (alreadyLinked) continue

            val linkTag = """  <link rel="stylesheet" type="text/css" href="$relativeCssHref"/>"""
            val updated = when {
                content.contains("</head>", ignoreCase = true) -> {
                    content.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$linkTag\n</head>")
                }
                content.contains("<body", ignoreCase = true) -> {
                    content.replaceFirst(
                        Regex("<body", RegexOption.IGNORE_CASE),
                        "<head>\n$linkTag\n</head>\n<body"
                    )
                }
                else -> "$linkTag\n$content"
            }
            if (updated != content) {
                chapterFile.writeText(updated, Charsets.UTF_8)
                updatedCount++
            }
        }
        updatedCount
    }

    fun hasExistingInlineToc(xhtmlContent: String): Boolean {
        return Regex(
            """<nav\b[^>]*(?:class\s*=\s*["'][^"']*\binline-toc\b[^"']*["']|role\s*=\s*["']doc-toc["']|epub:type\s*=\s*["']toc["'])""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(xhtmlContent)
    }

    /**
     * Inserts or replaces a <nav class="inline-toc"> block safely inside <body>.
     * Never corrupts the XML prolog, <!DOCTYPE>, or <head> even if cursorOffset is 0.
     */
    fun insertOrReplaceInlineToc(
        xhtmlContent: String,
        cursorOffset: Int,
        tocHtml: String,
        replaceExisting: Boolean
    ): InlineTocInsertResult {
        val existingNavRegex = Regex(
            """<nav\b[^>]*(?:class\s*=\s*["'][^"']*\binline-toc\b[^"']*["']|role\s*=\s*["']doc-toc["']|epub:type\s*=\s*["']toc["'])[^>]*>.*?</nav>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val existingMatch = existingNavRegex.find(xhtmlContent)
        if (existingMatch != null) {
            if (!replaceExisting) {
                return InlineTocInsertResult(
                    alreadyExists = true,
                    updatedContent = xhtmlContent,
                    newCursorOffset = cursorOffset
                )
            }
            val updated = xhtmlContent.replaceRange(existingMatch.range, tocHtml)
            return InlineTocInsertResult(
                alreadyExists = false,
                updatedContent = updated,
                newCursorOffset = existingMatch.range.first + tocHtml.length
            )
        }

        // Determine safe insertion index strictly inside <body>...</body>
        val bodyOpenMatch = Regex("""<body\b[^>]*>""", RegexOption.IGNORE_CASE).find(xhtmlContent)
        val bodyCloseMatch = Regex("""</body>""", RegexOption.IGNORE_CASE).find(xhtmlContent)

        val safePos = if (bodyOpenMatch != null) {
            val minBodyPos = bodyOpenMatch.range.last + 1
            val maxBodyPos = bodyCloseMatch?.range?.first ?: xhtmlContent.length
            if (cursorOffset in minBodyPos..maxBodyPos) {
                // Avoid splitting inside an HTML tag like <p class="|foo">
                snapOutOfHtmlTag(xhtmlContent, cursorOffset, minBodyPos, maxBodyPos)
            } else {
                minBodyPos
            }
        } else {
            // No <body> tag found; safe fallback at end if <?xml exists, else offset
            val xmlDeclEnd = Regex("""<\?xml[^?]*\?>\s*(?:<!DOCTYPE[^>]*>\s*)?""", RegexOption.IGNORE_CASE)
                .find(xhtmlContent)?.range?.last?.plus(1) ?: 0
            cursorOffset.coerceIn(xmlDeclEnd, xhtmlContent.length)
        }

        val insertion = "\n$tocHtml\n"
        val updated = buildString {
            append(xhtmlContent.substring(0, safePos))
            append(insertion)
            append(xhtmlContent.substring(safePos))
        }
        return InlineTocInsertResult(
            alreadyExists = false,
            updatedContent = updated,
            newCursorOffset = safePos + insertion.length
        )
    }

    private fun snapOutOfHtmlTag(text: String, pos: Int, minPos: Int, maxPos: Int): Int {
        val lastOpen = text.lastIndexOf('<', (pos - 1).coerceAtLeast(0))
        val lastClose = text.lastIndexOf('>', (pos - 1).coerceAtLeast(0))
        if (lastOpen > lastClose && lastOpen >= minPos) {
            val nextClose = text.indexOf('>', pos)
            if (nextClose in pos until maxPos) {
                return nextClose + 1
            }
        }
        return pos.coerceIn(minPos, maxPos)
    }

    /**
     * Builds a clean, valid XHTML5 <nav class="inline-toc"> link list parsed from nav/ncx & spine headings.
     */
    suspend fun buildInlineTocHtml(
        workspaceDir: File,
        opfRelativePath: String,
        currentChapterRel: String
    ): String = withContext(Dispatchers.IO) {
        val chapters = extractChapterList(workspaceDir, opfRelativePath)
        buildString {
            appendLine("""<nav class="inline-toc" role="doc-toc" aria-label="Table of Contents">""")
            appendLine("  <h2>Table of Contents</h2>")
            appendLine("  <ol>")
            for (ch in chapters) {
                val href = EpubEngine.computeRelativeHref(currentChapterRel, ch.relativePath)
                appendLine("""    <li><a href="${EpubEngine.escapeXml(href)}">${EpubEngine.escapeXml(ch.title)}</a></li>""")
            }
            appendLine("  </ol>")
            append("</nav>")
        }
    }

    /**
     * Calibre-grade multi-scope search supporting Normal, Whole Word, and Regex modes.
     */
    suspend fun findMatches(
        workspaceDir: File,
        opfRelativePath: String,
        activeFileRel: String?,
        activeBufferContent: String?,
        query: String,
        mode: FindMode,
        scope: FindScope,
        caseSensitive: Boolean
    ): Result<List<SearchMatchSnippet>> = withContext(Dispatchers.IO) {
        if (query.isEmpty()) return@withContext Result.success(emptyList())
        val regex = buildSearchRegex(query, mode, caseSensitive)
            .getOrElse { return@withContext Result.failure(it) }

        val targetFiles = resolveScopeFiles(workspaceDir, opfRelativePath, activeFileRel, scope)
        val results = mutableListOf<SearchMatchSnippet>()

        for (rel in targetFiles) {
            val content = if (rel == activeFileRel && activeBufferContent != null) {
                activeBufferContent
            } else {
                val file = runCatching { EpubEngine.safeResolve(workspaceDir, rel) }.getOrNull()
                if (file != null && file.exists()) file.readText(Charsets.UTF_8) else ""
            }
            if (content.isEmpty()) continue

            val lines = content.split("\n")
            var runningOffset = 0
            for ((idx, line) in lines.withIndex()) {
                for (m in regex.findAll(line)) {
                    val startInLine = m.range.first
                    val endInLine = m.range.last + 1
                    val snipStart = (startInLine - 24).coerceAtLeast(0)
                    val snipEnd = (endInLine + 36).coerceAtMost(line.length)
                    results += SearchMatchSnippet(
                        relativePath = rel,
                        lineNumber = idx + 1,
                        startOffset = runningOffset + startInLine,
                        endOffset = runningOffset + endInLine,
                        snippet = line.substring(snipStart, snipEnd).trim()
                    )
                    if (results.size >= 400) break
                }
                runningOffset += line.length + 1
                if (results.size >= 400) break
            }
        }
        Result.success(results)
    }

    /**
     * Multi-scope Replace All capturing full pre-replace Undo snapshots.
     */
    suspend fun replaceAll(
        workspaceDir: File,
        opfRelativePath: String,
        activeFileRel: String?,
        activeBufferContent: String?,
        query: String,
        replacement: String,
        mode: FindMode,
        scope: FindScope,
        caseSensitive: Boolean
    ): Result<ReplaceResult> = withContext(Dispatchers.IO) {
        if (query.isEmpty()) {
            return@withContext Result.success(ReplaceResult(0, 0, emptyMap()))
        }
        val regex = buildSearchRegex(query, mode, caseSensitive)
            .getOrElse { return@withContext Result.failure(it) }

        val targetFiles = resolveScopeFiles(workspaceDir, opfRelativePath, activeFileRel, scope)
        val undoSnapshots = mutableMapOf<String, String>()
        var filesModified = 0
        var totalMatches = 0

        for (rel in targetFiles) {
            val file = runCatching { EpubEngine.safeResolve(workspaceDir, rel) }.getOrNull() ?: continue
            if (!file.exists()) continue
            val original = if (rel == activeFileRel && activeBufferContent != null) {
                activeBufferContent
            } else {
                file.readText(Charsets.UTF_8)
            }
            val matchesCount = regex.findAll(original).count()
            if (matchesCount == 0) continue

            val replaced = if (mode == FindMode.REGEX) {
                regex.replace(original, replacement)
            } else {
                regex.replace(original) { Regex.escapeReplacement(replacement) }
            }
            if (replaced != original) {
                undoSnapshots[rel] = original
                file.writeText(replaced, Charsets.UTF_8)
                filesModified++
                totalMatches += matchesCount
            }
        }
        Result.success(ReplaceResult(filesModified, totalMatches, undoSnapshots))
    }

    /**
     * Check Book diagnostics (linear-time, strict XML validation, guaranteed unique IDs):
     * 1. Strict XML/XHTML well-formedness via both XmlPullParser & DocumentBuilder
     * 2. OPF manifest / spine integrity
     * 3. Broken internal href / src links
     * 4. Missing image alt attributes (with Quick Fix)
     * 5. Unused CSS class selectors (single linear class extraction pass, with brace-safe Quick Fix)
     */
    suspend fun checkBook(
        workspaceDir: File,
        opfRelativePath: String
    ): List<BookDiagnostic> = withContext(Dispatchers.IO) {
        val diagnostics = mutableListOf<BookDiagnostic>()
        fun addDiagnostic(
            keyPrefix: String,
            severity: DiagnosticSeverity,
            relativePath: String,
            lineNumber: Int?,
            columnNumber: Int?,
            title: String,
            detail: String,
            quickFixKind: QuickFixKind = QuickFixKind.NONE,
            quickFixPayload: String? = null
        ) {
            diagnostics += BookDiagnostic(
                id = "${keyPrefix}_${diagnostics.size}",
                severity = severity,
                relativePath = relativePath,
                lineNumber = lineNumber,
                columnNumber = columnNumber,
                title = title,
                detail = detail,
                quickFixKind = quickFixKind,
                quickFixPayload = quickFixPayload
            )
        }

        val files = listArchiveFiles(workspaceDir, opfRelativePath)
        val existingSet = files.map { it.relativePath }.toSet()
        val existingLowerSet = files.map { it.relativePath.lowercase() }.toSet()
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")

        // 1. Validate XML well-formedness on OPF, XHTML, NCX
        val allXhtmlContents = mutableMapOf<String, String>()
        val cssContents = mutableMapOf<String, String>()

        for (fileInfo in files) {
            val f = EpubEngine.safeResolve(workspaceDir, fileInfo.relativePath)
            if (!f.exists()) continue
            if (fileInfo.group in setOf(EpubFileGroup.TEXT, EpubFileGroup.NAVIGATION, EpubFileGroup.METADATA)) {
                val text = f.readText(Charsets.UTF_8)
                if (fileInfo.group == EpubFileGroup.TEXT || fileInfo.group == EpubFileGroup.NAVIGATION) {
                    allXhtmlContents[fileInfo.relativePath] = text
                }
                val xmlError = validateXmlStrict(text)
                if (xmlError != null) {
                    addDiagnostic(
                        keyPrefix = "xml_${fileInfo.relativePath}",
                        severity = DiagnosticSeverity.ERROR,
                        relativePath = fileInfo.relativePath,
                        lineNumber = xmlError.lineNumber,
                        columnNumber = xmlError.columnNumber,
                        title = "Malformed XML / XHTML",
                        detail = buildString {
                            append(xmlError.message)
                            if (xmlError.lineNumber != null) {
                                append(" (line ${xmlError.lineNumber}")
                                if (xmlError.columnNumber != null) append(", col ${xmlError.columnNumber}")
                                append(")")
                            }
                        }
                    )
                }
            } else if (fileInfo.group == EpubFileGroup.STYLES) {
                cssContents[fileInfo.relativePath] = f.readText(Charsets.UTF_8)
            }
        }

        // 2. OPF manifest & spine checks
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (opfFile.exists()) {
            val opfText = opfFile.readText(Charsets.UTF_8)
            val manifestItems = mutableMapOf<String, String>()
            for (m in Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfText)) {
                val id = extractAttr(m.value, "id") ?: continue
                val href = extractAttr(m.value, "href") ?: continue
                manifestItems[id] = EpubEngine.combineRelativePath(opfDirRel, href)
            }
            val manifestPathsLower = manifestItems.values.map { it.lowercase() }.toSet()

            for ((id, resolvedPath) in manifestItems) {
                if (resolvedPath !in existingSet && resolvedPath.lowercase() !in existingLowerSet) {
                    addDiagnostic(
                        keyPrefix = "manifest_missing_$id",
                        severity = DiagnosticSeverity.ERROR,
                        relativePath = opfRelativePath,
                        lineNumber = findLineNumber(opfText, id),
                        columnNumber = null,
                        title = "Missing manifest target",
                        detail = "Manifest item '$id' references missing file '$resolvedPath'."
                    )
                }
            }

            // Unregistered files in workspace
            for (f in files) {
                if (!f.relativePath.equals(opfRelativePath, ignoreCase = true) &&
                    f.relativePath.lowercase() !in manifestPathsLower
                ) {
                    addDiagnostic(
                        keyPrefix = "unregistered_${f.relativePath}",
                        severity = DiagnosticSeverity.WARNING,
                        relativePath = opfRelativePath,
                        lineNumber = null,
                        columnNumber = null,
                        title = "Unregistered archive asset",
                        detail = "'${f.relativePath}' exists in workspace but is missing from content.opf manifest.",
                        quickFixKind = QuickFixKind.REGISTER_MISSING_MANIFEST,
                        quickFixPayload = f.relativePath
                    )
                }
            }

            // Spine itemrefs
            val spineRefs = Regex("""<itemref\b[^>]*>""", RegexOption.IGNORE_CASE)
                .findAll(opfText)
                .mapNotNull { extractAttr(it.value, "idref") }
            for (ref in spineRefs) {
                if (ref !in manifestItems) {
                    addDiagnostic(
                        keyPrefix = "spine_broken_$ref",
                        severity = DiagnosticSeverity.ERROR,
                        relativePath = opfRelativePath,
                        lineNumber = findLineNumber(opfText, ref),
                        columnNumber = null,
                        title = "Broken spine reference",
                        detail = "Spine itemref '$ref' does not exist in <manifest>."
                    )
                }
            }
        }

        // 3. Broken internal href/src links & 4. Missing img alt attributes
        val linkRegex = Regex("""\b(?:href|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val imgRegex = Regex("""<img\b([^>]*)>""", RegexOption.IGNORE_CASE)

        for ((relPath, xhtml) in allXhtmlContents) {
            val baseDir = relPath.substringBeforeLast('/', "")
            for (m in linkRegex.findAll(xhtml)) {
                val target = m.groupValues[1].trim()
                if (target.isEmpty() || target.startsWith("#") ||
                    target.startsWith("http://", ignoreCase = true) ||
                    target.startsWith("https://", ignoreCase = true) ||
                    target.startsWith("mailto:", ignoreCase = true) ||
                    target.startsWith("data:", ignoreCase = true)
                ) continue

                val resolved = EpubEngine.combineRelativePath(baseDir, target)
                if (resolved !in existingSet && resolved.lowercase() !in existingLowerSet) {
                    addDiagnostic(
                        keyPrefix = "broken_link_$relPath",
                        severity = DiagnosticSeverity.ERROR,
                        relativePath = relPath,
                        lineNumber = offsetToLine(xhtml, m.range.first),
                        columnNumber = null,
                        title = "Broken internal link",
                        detail = "Reference '$target' resolves to missing file '$resolved'."
                    )
                }
            }

            for (m in imgRegex.findAll(xhtml)) {
                val attrs = m.groupValues[1]
                if (!Regex("""\balt\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)) {
                    addDiagnostic(
                        keyPrefix = "missing_alt_$relPath",
                        severity = DiagnosticSeverity.WARNING,
                        relativePath = relPath,
                        lineNumber = offsetToLine(xhtml, m.range.first),
                        columnNumber = null,
                        title = "Missing image alt attribute",
                        detail = "Accessibility warning: <img> tag is missing an alt description.",
                        quickFixKind = QuickFixKind.ADD_MISSING_ALT,
                        quickFixPayload = relPath
                    )
                }
            }
        }

        // 5. Unused CSS class selectors — ONE linear pass to collect all referenced CSS classes!
        val usedClasses = HashSet<String>()
        val classAttrRegex = Regex("""\bclass\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (xhtml in allXhtmlContents.values) {
            for (m in classAttrRegex.findAll(xhtml)) {
                val tokens = m.groupValues[1].trim().split(Regex("\\s+"))
                for (tok in tokens) {
                    if (tok.isNotEmpty()) usedClasses += tok
                }
            }
        }

        val cssClassRuleRegex = Regex("""(?:^|[},;\s])\.([a-zA-Z_-][a-zA-Z0-9_-]*)\s*\{""")
        for ((cssPath, css) in cssContents) {
            // Strip CSS comments before scanning selectors
            val strippedCss = css.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)) { " ".repeat(it.value.length) }
            val seenInFile = HashSet<String>()
            for (m in cssClassRuleRegex.findAll(strippedCss)) {
                val className = m.groupValues[1]
                if (!seenInFile.add(className)) continue
                if (className !in usedClasses) {
                    addDiagnostic(
                        keyPrefix = "unused_css_${cssPath}_$className",
                        severity = DiagnosticSeverity.INFO,
                        relativePath = cssPath,
                        lineNumber = offsetToLine(css, m.range.first),
                        columnNumber = null,
                        title = "Unused CSS class '.$className'",
                        detail = "Selector '.$className' is not referenced in any XHTML document.",
                        quickFixKind = QuickFixKind.REMOVE_UNUSED_CSS,
                        quickFixPayload = className
                    )
                }
            }
        }

        diagnostics
    }

    suspend fun applyQuickFix(
        workspaceDir: File,
        opfRelativePath: String,
        diagnostic: BookDiagnostic
    ): Boolean = withContext(Dispatchers.IO) {
        when (diagnostic.quickFixKind) {
            QuickFixKind.ADD_MISSING_ALT -> {
                val file = EpubEngine.safeResolve(workspaceDir, diagnostic.relativePath)
                if (!file.exists()) return@withContext false
                val text = file.readText(Charsets.UTF_8)
                val fixed = Regex("""<img\b([^>]*)>""", RegexOption.IGNORE_CASE)
                    .replace(text) { m ->
                        val inside = m.groupValues[1]
                        if (Regex("""\balt\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(inside)) {
                            m.value
                        } else {
                            val trimmed = inside.trimEnd()
                            if (trimmed.endsWith("/")) {
                                """<img ${trimmed.dropLast(1).trim()} alt="Illustration"/>"""
                            } else {
                                """<img ${trimmed.trim()} alt="Illustration">"""
                            }
                        }
                    }
                if (fixed != text) {
                    file.writeText(fixed, Charsets.UTF_8)
                    true
                } else false
            }

            QuickFixKind.REMOVE_UNUSED_CSS -> {
                val className = diagnostic.quickFixPayload ?: return@withContext false
                val file = EpubEngine.safeResolve(workspaceDir, diagnostic.relativePath)
                if (!file.exists()) return@withContext false
                val text = file.readText(Charsets.UTF_8)
                val fixed = removeCssClassRuleSafely(text, className)
                if (fixed != text) {
                    file.writeText(fixed, Charsets.UTF_8)
                    true
                } else false
            }

            QuickFixKind.REGISTER_MISSING_MANIFEST -> {
                val missingRel = diagnostic.quickFixPayload ?: return@withContext false
                val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
                if (!opfFile.exists()) return@withContext false
                val hrefRel = EpubEngine.computeRelativeHref(opfRelativePath, missingRel)
                val ext = missingRel.substringAfterLast('.', "").lowercase()
                val mime = when (ext) {
                    "css" -> "text/css"
                    "xhtml", "html" -> "application/xhtml+xml"
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "ttf" -> "font/ttf"
                    "otf" -> "font/otf"
                    "woff2" -> "font/woff2"
                    else -> "application/octet-stream"
                }
                val id = "fix_${UUID.randomUUID().toString().take(6)}"
                val opf = opfFile.readText(Charsets.UTF_8)
                val updated = opf.replace(
                    "</manifest>",
                    """    <item id="$id" href="$hrefRel" media-type="$mime"/>""" + "\n  </manifest>"
                )
                opfFile.writeText(updated, Charsets.UTF_8)
                true
            }

            QuickFixKind.NONE -> false
        }
    }

    /**
     * Removes simple standalone CSS class blocks `.className { ... }` cleanly in linear time
     * without catastrophic regex backtracking.
     */
    private fun removeCssClassRuleSafely(css: String, className: String): String {
        val pattern = Regex("""(^|[}\n;])[ \t]*\.${Regex.escape(className)}\s*\{""")
        var current = css
        while (true) {
            val match = pattern.find(current) ?: break
            val prefixKeepEnd = match.groupValues[1].let { prefix ->
                if (prefix.isEmpty()) match.range.first else match.range.first + prefix.length
            }
            val openBraceIdx = current.indexOf('{', prefixKeepEnd)
            if (openBraceIdx < 0) break

            var depth = 0
            var closeBraceIdx = -1
            for (i in openBraceIdx until current.length) {
                when (current[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            closeBraceIdx = i
                            break
                        }
                    }
                }
            }
            if (closeBraceIdx < 0) break

            var removeEnd = closeBraceIdx + 1
            while (removeEnd < current.length && (current[removeEnd] == ' ' || current[removeEnd] == '\t' || current[removeEnd] == '\r' || current[removeEnd] == '\n')) {
                removeEnd++
            }
            current = current.substring(0, prefixKeepEnd) +
                (if (prefixKeepEnd > 0 && current[prefixKeepEnd - 1] != '\n') "\n" else "") +
                current.substring(removeEnd)
        }
        return current
    }

    fun updateOpfMetadataFields(
        workspaceDir: File,
        opfRelativePath: String,
        title: String,
        authors: List<String>,
        publisher: String,
        language: String,
        description: String,
        isbn: String,
        tags: List<String>
    ) {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return
        var opf = opfFile.readText(Charsets.UTF_8)

        fun upsertDc(tag: String, value: String) {
            val escaped = EpubEngine.escapeXml(value)
            val rx = Regex("""<dc:$tag\b[^>]*>.*?</dc:$tag>""", RegexOption.DOT_MATCHES_ALL)
            opf = if (rx.containsMatchIn(opf)) {
                opf.replaceFirst(rx, "<dc:$tag>$escaped</dc:$tag>")
            } else if (value.isNotBlank()) {
                opf.replace("</metadata>", "    <dc:$tag>$escaped</dc:$tag>\n  </metadata>")
            } else {
                opf
            }
        }

        upsertDc("title", title)
        if (authors.isNotEmpty()) upsertDc("creator", authors.first())
        if (publisher.isNotBlank()) upsertDc("publisher", publisher)
        if (language.isNotBlank()) upsertDc("language", language)
        if (description.isNotBlank()) upsertDc("description", description)

        opf = opf.replace(Regex("""\s*<dc:subject\b[^>]*>.*?</dc:subject>""", RegexOption.DOT_MATCHES_ALL), "")
        if (tags.isNotEmpty()) {
            val subjectTags = tags.joinToString("\n") { "    <dc:subject>${EpubEngine.escapeXml(it)}</dc:subject>" }
            opf = opf.replace("</metadata>", "$subjectTags\n  </metadata>")
        }

        if (isbn.isNotBlank() && !opf.contains(isbn)) {
            opf = opf.replace(
                "</metadata>",
                """    <dc:identifier opf:scheme="ISBN">${EpubEngine.escapeXml(isbn)}</dc:identifier>""" + "\n  </metadata>"
            )
        }

        opfFile.writeText(opf, Charsets.UTF_8)
    }

    private fun getSpineChapterPaths(workspaceDir: File, opfRelativePath: String): List<String> {
        val opfFile = EpubEngine.safeResolve(workspaceDir, opfRelativePath)
        if (!opfFile.exists()) return emptyList()
        val opfText = opfFile.readText(Charsets.UTF_8)
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")
        val idToHref = mutableMapOf<String, String>()
        for (m in Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfText)) {
            val id = extractAttr(m.value, "id") ?: continue
            val href = extractAttr(m.value, "href") ?: continue
            idToHref[id] = href
        }
        return Regex("""<itemref\b[^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(opfText)
            .mapNotNull { extractAttr(it.value, "idref") }
            .mapNotNull { idToHref[it] }
            .map { EpubEngine.combineRelativePath(opfDirRel, it) }
            .toList()
    }

    private fun findManifestItemTagByHref(
        opfContent: String,
        opfRelativePath: String,
        targetRelativePath: String
    ): String? {
        val opfDirRel = opfRelativePath.substringBeforeLast('/', "")
        val items = Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfContent)
        for (m in items) {
            val href = extractAttr(m.value, "href") ?: continue
            val resolved = EpubEngine.combineRelativePath(opfDirRel, href)
            if (resolved.equals(targetRelativePath, ignoreCase = true)) {
                return m.value
            }
        }
        return null
    }

    private fun extractAttr(tag: String, attrName: String): String? {
        val rx = Regex("""\b${Regex.escape(attrName)}\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
        val match = rx.find(tag) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }
    }

    private fun stripTokenFromPropertiesAttr(opf: String, token: String): String {
        return Regex("""\s+properties\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).replace(opf) { m ->
            val remaining = m.groupValues[1]
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() && !it.equals(token, ignoreCase = true) }
            if (remaining.isEmpty()) "" else """ properties="${remaining.joinToString(" ")}""""
        }
    }

    private fun addTokenToItemProperties(itemTag: String, token: String): String {
        val propRegex = Regex("""properties\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        val match = propRegex.find(itemTag)
        return if (match != null) {
            val tokens = match.groupValues[1].split(Regex("\\s+")).filter { it.isNotBlank() }.toMutableList()
            if (tokens.none { it.equals(token, ignoreCase = true) }) tokens += token
            itemTag.replaceRange(match.range, """properties="${tokens.joinToString(" ")}"""")
        } else if (itemTag.trimEnd().endsWith("/>")) {
            itemTag.replace("/>", """ properties="$token"/>""")
        } else {
            itemTag.replace(">", """ properties="$token">""")
        }
    }

    private suspend fun resolveScopeFiles(
        workspaceDir: File,
        opfRelativePath: String,
        activeFileRel: String?,
        scope: FindScope
    ): List<String> {
        if (scope == FindScope.CURRENT_FILE) {
            return listOfNotNull(activeFileRel)
        }
        val files = listArchiveFiles(workspaceDir, opfRelativePath)
        return when (scope) {
            FindScope.ALL_TEXT -> files.filter {
                it.group == EpubFileGroup.TEXT || it.group == EpubFileGroup.NAVIGATION
            }.map { it.relativePath }
            FindScope.ALL_STYLES -> files.filter { it.group == EpubFileGroup.STYLES }.map { it.relativePath }
            FindScope.ALL_BOOK -> files.filter { it.isEditableText }.map { it.relativePath }
            FindScope.CURRENT_FILE -> listOfNotNull(activeFileRel)
        }
    }

    private fun buildSearchRegex(
        query: String,
        mode: FindMode,
        caseSensitive: Boolean
    ): Result<Regex> {
        val options = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val pattern = when (mode) {
            FindMode.NORMAL -> Regex.escape(query)
            FindMode.WHOLE_WORD -> """\b${Regex.escape(query)}\b"""
            FindMode.REGEX -> query
        }
        return runCatching { Regex(pattern, options) }
    }

    /**
     * Strict XML/XHTML validation using XmlPullParser (for exact Expat/KXml errors with line/column)
     * plus DocumentBuilder verification so broken XHTML shown in WebView Preview is ALWAYS reported.
     */
    private fun validateXmlStrict(content: String): XmlValidationFailure? {
        // 1. Check prolog rule: XML declaration must appear at byte 0 (after optional BOM/whitespace)
        val trimmedStart = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val xmlDeclIdx = content.indexOf("<?xml", ignoreCase = true)
        if (xmlDeclIdx > 0 && !trimmedStart.startsWith("<?xml", ignoreCase = true)) {
            return XmlValidationFailure(
                message = "XML declaration allowed only at the start of the document",
                lineNumber = offsetToLine(content, xmlDeclIdx),
                columnNumber = 1
            )
        }

        // 2. XmlPullParser strict pass (catches undeclared prefixes, mismatched tags, unclosed elements)
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(content))
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                event = parser.next()
            }
        } catch (e: XmlPullParserException) {
            return XmlValidationFailure(
                message = e.message?.substringBefore("\n")?.trim() ?: "Malformed XML syntax",
                lineNumber = e.lineNumber.takeIf { it > 0 },
                columnNumber = e.columnNumber.takeIf { it > 0 }
            )
        } catch (e: Exception) {
            return XmlValidationFailure(
                message = e.message ?: "XML parse failure",
                lineNumber = 1,
                columnNumber = 1
            )
        }

        // 3. DocumentBuilder pass (catches additional DOM/entity issues without swallowing errors)
        var firstError: SAXParseException? = null
        try {
            val builder = EpubEngine.newSafeDocumentBuilderFactory().newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.setErrorHandler(object : ErrorHandler {
                override fun warning(exception: SAXParseException) {}
                override fun error(exception: SAXParseException) {
                    if (firstError == null) firstError = exception
                }
                override fun fatalError(exception: SAXParseException) {
                    if (firstError == null) firstError = exception
                }
            })
            builder.parse(InputSource(StringReader(content)))
        } catch (e: SAXParseException) {
            val err = firstError ?: e
            return XmlValidationFailure(
                message = err.message ?: "Malformed XML",
                lineNumber = err.lineNumber.takeIf { it > 0 },
                columnNumber = err.columnNumber.takeIf { it > 0 }
            )
        } catch (e: Exception) {
            val err = firstError
            return XmlValidationFailure(
                message = err?.message ?: e.message ?: "Malformed XML",
                lineNumber = err?.lineNumber?.takeIf { it > 0 },
                columnNumber = err?.columnNumber?.takeIf { it > 0 }
            )
        }

        return firstError?.let {
            XmlValidationFailure(
                message = it.message ?: "Malformed XML",
                lineNumber = it.lineNumber.takeIf { l -> l > 0 },
                columnNumber = it.columnNumber.takeIf { c -> c > 0 }
            )
        }
    }

    private fun offsetToLine(content: String, offset: Int): Int {
        var line = 1
        val limit = offset.coerceAtMost(content.length)
        for (i in 0 until limit) {
            if (content[i] == '\n') line++
        }
        return line
    }

    private fun findLineNumber(content: String, needle: String): Int? {
        val idx = content.indexOf(needle)
        return if (idx >= 0) offsetToLine(content, idx) else null
    }

    private fun queryDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }
}

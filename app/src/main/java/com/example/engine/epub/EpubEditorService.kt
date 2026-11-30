package com.example.engine.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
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

/**
 * Calibre-grade EPUB editing operations:
 * - File tree indexing with active cover & ToC markers
 * - External asset injection (fonts, images, CSS, chapters) with auto content.opf registration
 * - Set as Cover (EPUB 2 + EPUB 3) & Set as Table of Contents
 * - Apply CSS to All Spine Chapters (duplicate-safe)
 * - Insert Inline ToC at cursor position
 * - Multi-scope Find & Replace (Normal, Whole Word, Regex) with Undo snapshots
 * - Check Book validator (XML line/column errors, OPF integrity, broken href/src, missing alt, unused CSS)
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
                    ext == "ncx" || rel == activeTocRel || file.name.lowercase().startsWith("nav.") -> EpubFileGroup.NAVIGATION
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

    private fun resolveActiveTocRelativePath(opfContent: String, opfDirRel: String): String? {
        val navMatch = Regex("""<item\b[^>]*properties\s*=\s*"[^"]*\bnav\b[^"]*"[^>]*>""")
            .find(opfContent)
        if (navMatch != null) {
            val href = Regex("""href\s*=\s*"([^"]+)"""").find(navMatch.value)?.groupValues?.get(1)
            if (!href.isNullOrBlank()) return EpubEngine.combineRelativePath(opfDirRel, href)
        }
        val spineTocId = Regex("""<spine\b[^>]*toc\s*=\s*"([^"]+)"""")
            .find(opfContent)?.groupValues?.get(1)
        if (!spineTocId.isNullOrBlank()) {
            val itemMatch = Regex("""<item\b[^>]*id\s*=\s*"${Regex.escape(spineTocId)}"[^>]*>""")
                .find(opfContent)
            val href = itemMatch?.let {
                Regex("""href\s*=\s*"([^"]+)"""").find(it.value)?.groupValues?.get(1)
            }
            if (!href.isNullOrBlank()) return EpubEngine.combineRelativePath(opfDirRel, href)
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

        // Strip previous cover-image property from any other item
        opf = opf.replace(Regex("""\s+properties="cover-image""""), "")

        val existingItemRegex = Regex("""<item\b[^>]*href="${Regex.escape(hrefRel)}"[^>]*/>""")
        val itemId: String
        val match = existingItemRegex.find(opf)
        if (match != null) {
            val tag = match.value
            itemId = Regex("""id="([^"]+)"""").find(tag)?.groupValues?.get(1) ?: "cover-image"
            val updatedTag = if (tag.contains("properties=")) {
                tag.replace(Regex("""properties="([^"]*)""""), """properties="$1 cover-image"""")
            } else {
                tag.replace("/>", """ properties="cover-image"/>""")
            }
            opf = opf.replace(tag, updatedTag)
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

        // Update or insert EPUB 2 <meta name="cover" content="..."/>
        val metaCoverRegex = Regex("""<meta\b[^>]*name="cover"[^>]*/>""")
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

        val itemRegex = Regex("""<item\b[^>]*href="${Regex.escape(hrefRel)}"[^>]*/>""")
        val match = itemRegex.find(opf)
        val itemId: String

        if (isNcx) {
            itemId = match?.let { Regex("""id="([^"]+)"""").find(it.value)?.groupValues?.get(1) } ?: "ncx"
            if (match == null) {
                opf = opf.replace(
                    "</manifest>",
                    """    <item id="$itemId" href="$hrefRel" media-type="application/x-dtbncx+xml"/>""" + "\n  </manifest>"
                )
            }
            opf = if (Regex("""<spine\b[^>]*toc="[^"]*"""").containsMatchIn(opf)) {
                opf.replace(Regex("""(<spine\b[^>]*toc=")[^"]*(")"""), "$1$itemId$2")
            } else {
                opf.replace("<spine", """<spine toc="$itemId"""")
            }
        } else {
            // Remove previous nav property from other items
            opf = opf.replace(Regex("""\s+properties="nav""""), "")
            if (match != null) {
                val tag = match.value
                val updatedTag = if (tag.contains("properties=")) {
                    tag.replace(Regex("""properties="([^"]*)""""), """properties="$1 nav"""")
                } else {
                    tag.replace("/>", """ properties="nav"/>""")
                }
                opf = opf.replace(tag, updatedTag)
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

            // Skip if already linked (checks exact href or filename match in a stylesheet link)
            val alreadyLinked = Regex(
                """<link\b[^>]*rel\s*=\s*"stylesheet"[^>]*href\s*=\s*"[^"]*${Regex.escape(relativeCssHref)}"[^>]*>""",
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

    /**
     * Builds a formatted <nav class="inline-toc"> link list parsed from spine chapter headings
     * ready to drop at the active cursor position.
     */
    suspend fun buildInlineTocHtml(
        workspaceDir: File,
        opfRelativePath: String,
        currentChapterRel: String
    ): String = withContext(Dispatchers.IO) {
        val spineChapters = getSpineChapterPaths(workspaceDir, opfRelativePath)
        val headingRegex = Regex("""<h([1-2])\b[^>]*>(.*?)</h\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val items = mutableListOf<Pair<String, String>>()

        for (chapterRel in spineChapters) {
            val file = runCatching { EpubEngine.safeResolve(workspaceDir, chapterRel) }.getOrNull() ?: continue
            if (!file.exists()) continue
            val text = file.readText(Charsets.UTF_8)
            val href = EpubEngine.computeRelativeHref(currentChapterRel, chapterRel)
            val matches = headingRegex.findAll(text).toList()
            if (matches.isEmpty()) {
                items += href to file.nameWithoutExtension.replace('_', ' ')
            } else {
                for (m in matches.take(3)) {
                    val label = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
                    if (label.isNotBlank()) {
                        items += href to label
                    }
                }
            }
        }

        buildString {
            appendLine("""<nav class="inline-toc" aria-label="Table of Contents">""")
            appendLine("  <h2>Table of Contents</h2>")
            appendLine("  <ol>")
            for ((href, label) in items) {
                appendLine("""    <li><a href="${EpubEngine.escapeXml(href)}">${EpubEngine.escapeXml(label)}</a></li>""")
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
     * Check Book diagnostics:
     * 1. XML/XHTML well-formedness with exact line & column numbers
     * 2. OPF manifest / spine integrity
     * 3. Broken internal href / src links
     * 4. Missing image alt attributes (with Quick Fix)
     * 5. Unused CSS class selectors (with Quick Fix)
     */
    suspend fun checkBook(
        workspaceDir: File,
        opfRelativePath: String
    ): List<BookDiagnostic> = withContext(Dispatchers.IO) {
        val diagnostics = mutableListOf<BookDiagnostic>()
        val files = listArchiveFiles(workspaceDir, opfRelativePath)
        val existingSet = files.map { it.relativePath }.toSet()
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
                    diagnostics += BookDiagnostic(
                        id = "xml_${fileInfo.relativePath}_${xmlError.lineNumber}",
                        severity = DiagnosticSeverity.ERROR,
                        relativePath = fileInfo.relativePath,
                        lineNumber = xmlError.lineNumber.takeIf { it > 0 },
                        columnNumber = xmlError.columnNumber.takeIf { it > 0 },
                        title = "Malformed XML / XHTML",
                        detail = "${xmlError.message ?: "Syntax error"} (line ${xmlError.lineNumber}, col ${xmlError.columnNumber})"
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
            val manifestItems = Regex("""<item\b[^>]*id="([^"]+)"[^>]*href="([^"]+)"[^>]*/>""")
                .findAll(opfText)
                .map { it.groupValues[1] to EpubEngine.combineRelativePath(opfDirRel, it.groupValues[2]) }
                .toMap()
            val manifestPaths = manifestItems.values.toSet()

            for ((id, resolvedPath) in manifestItems) {
                if (resolvedPath !in existingSet) {
                    diagnostics += BookDiagnostic(
                        id = "manifest_missing_$id",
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
                if (f.relativePath != opfRelativePath && f.relativePath !in manifestPaths) {
                    diagnostics += BookDiagnostic(
                        id = "unregistered_${f.relativePath}",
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
            val spineRefs = Regex("""<itemref\b[^>]*idref="([^"]+)"""").findAll(opfText).map { it.groupValues[1] }
            for (ref in spineRefs) {
                if (ref !in manifestItems) {
                    diagnostics += BookDiagnostic(
                        id = "spine_broken_$ref",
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
        val linkRegex = Regex("""(?:href|src)\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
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
                if (resolved !in existingSet) {
                    diagnostics += BookDiagnostic(
                        id = "broken_link_${relPath}_${m.range.first}",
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
                if (!attrs.contains("alt=", ignoreCase = true)) {
                    diagnostics += BookDiagnostic(
                        id = "missing_alt_${relPath}_${m.range.first}",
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

        // 5. Unused CSS class selectors
        val combinedMarkup = allXhtmlContents.values.joinToString("\n")
        val cssClassRuleRegex = Regex("""\.([a-zA-Z_-][a-zA-Z0-9_-]*)\s*\{[^}]*\}""")
        for ((cssPath, css) in cssContents) {
            for (m in cssClassRuleRegex.findAll(css)) {
                val className = m.groupValues[1]
                val used = Regex("""class\s*=\s*"[^"]*\b${Regex.escape(className)}\b[^"]*"""")
                    .containsMatchIn(combinedMarkup)
                if (!used) {
                    diagnostics += BookDiagnostic(
                        id = "unused_css_${cssPath}_$className",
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
                val fixed = Regex("""<img\b((?:(?!alt=)[^>])*)>""", RegexOption.IGNORE_CASE)
                    .replace(text) { m ->
                        val inside = m.groupValues[1].trimEnd()
                        if (inside.endsWith("/")) {
                            """<img ${inside.dropLast(1).trim()} alt="Illustration"/>"""
                        } else {
                            """<img $inside alt="Illustration">"""
                        }
                    }
                file.writeText(fixed, Charsets.UTF_8)
                fixed != text
            }

            QuickFixKind.REMOVE_UNUSED_CSS -> {
                val className = diagnostic.quickFixPayload ?: return@withContext false
                val file = EpubEngine.safeResolve(workspaceDir, diagnostic.relativePath)
                if (!file.exists()) return@withContext false
                val text = file.readText(Charsets.UTF_8)
                val fixed = Regex("""\s*\.${Regex.escape(className)}\s*\{[^}]*\}\s*""")
                    .replace(text, "\n")
                file.writeText(fixed.trim() + "\n", Charsets.UTF_8)
                fixed != text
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

        // Replace subjects cleanly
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
        val idToHref = Regex("""<item\b[^>]*id="([^"]+)"[^>]*href="([^"]+)"""")
            .findAll(opfText)
            .associate { it.groupValues[1] to it.groupValues[2] }
        return Regex("""<itemref\b[^>]*idref="([^"]+)"""")
            .findAll(opfText)
            .mapNotNull { idToHref[it.groupValues[1]] }
            .map { EpubEngine.combineRelativePath(opfDirRel, it) }
            .toList()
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

    private fun validateXmlStrict(content: String): SAXParseException? {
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
            return firstError ?: e
        } catch (_: Exception) {
            return firstError
        }
        return firstError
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

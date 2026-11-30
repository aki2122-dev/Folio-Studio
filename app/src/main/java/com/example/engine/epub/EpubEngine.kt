package com.example.engine.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

data class ParsedEpubMetadata(
    val title: String,
    val authors: List<String>,
    val publisher: String,
    val language: String,
    val isbn: String,
    val description: String,
    val tags: List<String>,
    val series: String = "",
    val seriesIndex: Double? = null,
    val opfRelativePath: String,
    val coverRelativePath: String?,
    val chapterCount: Int,
    val wordCount: Int
)

/**
 * Hardened Native Kotlin EPUB 2/3 Archive Engine:
 * - Spec-compliant ZIP repacking (STORED mimetype first, 20 bytes, CRC-32 0x2cab616f)
 * - Zip Slip canonicalPath protection on unpack
 * - XXE-safe DocumentBuilderFactory for all XML/XHTML/OPF parsing
 * - Dynamic META-INF/container.xml rootfile resolution via XmlPullParser
 * - Two-pass BitmapFactory inSampleSize cover downsampling (max ~600px width)
 * - Automatic pre-plugin rollback snapshots
 */
class EpubEngine(private val context: Context) {

    private val booksDir: File
        get() = File(context.filesDir, "books").apply { mkdirs() }

    private val coversDir: File
        get() = File(context.filesDir, "covers").apply { mkdirs() }

    private val workspacesDir: File
        get() = File(context.filesDir, "workspaces").apply { mkdirs() }

    private val snapshotsDir: File
        get() = File(context.filesDir, "snapshots").apply { mkdirs() }

    fun getBookFile(bookId: String): File = File(booksDir, "$bookId.epub")
    fun getCoverFile(bookId: String): File = File(coversDir, "$bookId.jpg")
    fun getWorkspaceDir(bookId: String): File = File(workspacesDir, bookId)
    fun getSnapshotFile(bookId: String): File = File(snapshotsDir, "$bookId.epub.bak")

    fun hasRollbackSnapshot(bookId: String): Boolean =
        File(File(context.filesDir, "snapshots"), "$bookId.epub.bak").exists()

    suspend fun createRollbackSnapshot(bookId: String): Boolean = withContext(Dispatchers.IO) {
        val src = getBookFile(bookId)
        if (!src.exists()) return@withContext false
        val dst = getSnapshotFile(bookId)
        src.copyTo(dst, overwrite = true)
        true
    }

    suspend fun restoreRollbackSnapshot(bookId: String): Boolean = withContext(Dispatchers.IO) {
        val snap = getSnapshotFile(bookId)
        if (!snap.exists()) return@withContext false
        val dst = getBookFile(bookId)
        snap.copyTo(dst, overwrite = true)
        snap.delete()
        val workspace = getWorkspaceDir(bookId)
        if (workspace.exists()) {
            unpackEpubToWorkspace(dst, workspace)
        }
        true
    }

    suspend fun deleteBookAssets(bookId: String) = withContext(Dispatchers.IO) {
        getBookFile(bookId).delete()
        getCoverFile(bookId).delete()
        getSnapshotFile(bookId).delete()
        getWorkspaceDir(bookId).deleteRecursively()
    }

    suspend fun copyUriToBookFile(uri: Uri, bookId: String): File = withContext(Dispatchers.IO) {
        val target = getBookFile(bookId)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Unable to read selected EPUB file.")
        target
    }

    suspend fun exportBookFileToUri(bookId: String, destUri: Uri): Boolean = withContext(Dispatchers.IO) {
        val src = getBookFile(bookId)
        if (!src.exists()) return@withContext false
        context.contentResolver.openOutputStream(destUri)?.use { output ->
            FileInputStream(src).use { input ->
                input.copyTo(output)
            }
        } ?: return@withContext false
        true
    }

    /**
     * Unpacks an EPUB archive with strict Zip Slip canonical path protection.
     */
    suspend fun unpackEpubToWorkspace(epubFile: File, workspaceDir: File): File =
        withContext(Dispatchers.IO) {
            if (workspaceDir.exists()) {
                workspaceDir.deleteRecursively()
            }
            workspaceDir.mkdirs()
            val canonicalRoot = workspaceDir.canonicalPath + File.separator

            ZipInputStream(BufferedInputStream(FileInputStream(epubFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val safeName = entry.name.replace("\\", "/").trimStart('/')
                    if (safeName.isNotEmpty()) {
                        val outFile = File(workspaceDir, safeName)
                        val canonicalOut = outFile.canonicalPath
                        if (!canonicalOut.startsWith(canonicalRoot)) {
                            throw SecurityException("Zip Slip path traversal detected: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                                zis.copyTo(bos)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            workspaceDir
        }

    /**
     * Spec-compliant EPUB ZIP repacking:
     * 1. Writes `mimetype` (`application/epub+zip`) FIRST using ZipEntry.STORED (uncompressed),
     *    exact size 20 bytes, and exact CRC-32 0x2cab616f.
     * 2. Deflates all remaining workspace files using POSIX `/` separators.
     */
    suspend fun repackWorkspaceToEpub(workspaceDir: File, outputEpub: File): File =
        withContext(Dispatchers.IO) {
            outputEpub.parentFile?.mkdirs()
            val tempFile = File(outputEpub.parentFile, "${outputEpub.name}.tmp")
            val mimeBytes = EPUB_MIMETYPE.toByteArray(Charsets.US_ASCII)

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { zos ->
                // 1. Mandatory uncompressed mimetype as very first ZIP entry
                val mimeEntry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimeBytes.size.toLong()
                    compressedSize = mimeBytes.size.toLong()
                    crc = EPUB_MIMETYPE_CRC32
                }
                zos.putNextEntry(mimeEntry)
                zos.write(mimeBytes)
                zos.closeEntry()

                // 2. Remaining entries sorted deterministically
                val canonicalRoot = workspaceDir.canonicalPath
                val allFiles = workspaceDir.walkTopDown()
                    .filter { it.isFile }
                    .sortedBy { it.canonicalPath }
                    .toList()

                for (file in allFiles) {
                    val relPath = file.canonicalPath
                        .removePrefix(canonicalRoot)
                        .trimStart(File.separatorChar)
                        .replace(File.separatorChar, '/')
                    if (relPath == "mimetype" || relPath.isEmpty()) continue
                    val entry = ZipEntry(relPath).apply {
                        method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(entry)
                    BufferedInputStream(FileInputStream(file)).use { bis ->
                        bis.copyTo(zos)
                    }
                    zos.closeEntry()
                }
            }

            if (outputEpub.exists()) outputEpub.delete()
            if (!tempFile.renameTo(outputEpub)) {
                tempFile.copyTo(outputEpub, overwrite = true)
                tempFile.delete()
            }
            outputEpub
        }

    /**
     * Dynamically locates the OPF file via META-INF/container.xml using XmlPullParser
     * instead of hardcoding OEBPS/content.opf.
     */
    fun resolveOpfRelativePath(workspaceDir: File): String {
        val containerFile = File(workspaceDir, "META-INF/container.xml")
        if (containerFile.exists()) {
            try {
                FileInputStream(containerFile).use { stream ->
                    val parser = Xml.newPullParser()
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                    parser.setInput(stream, null)
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        if (event == XmlPullParser.START_TAG &&
                            parser.name.substringAfter(':').equals("rootfile", ignoreCase = true)
                        ) {
                            val fullPath = parser.getAttributeValue(null, "full-path")
                            if (!fullPath.isNullOrBlank()) {
                                return decodeUriPath(fullPath).trimStart('/')
                            }
                        }
                        event = parser.next()
                    }
                }
            } catch (_: Exception) {
                // Fall back to searching for .opf
            }
        }
        val fallback = workspaceDir.walkTopDown()
            .firstOrNull { it.isFile && it.extension.equals("opf", ignoreCase = true) }
        if (fallback != null) {
            return fallback.canonicalPath
                .removePrefix(workspaceDir.canonicalPath)
                .trimStart(File.separatorChar)
                .replace(File.separatorChar, '/')
        }
        return "OEBPS/content.opf"
    }

    /**
     * Parses OPF metadata, series, spine chapter count, approximate word count, and cover path safely.
     * Uses DOM parsing first and falls back to XmlPullParser if DOM encounters malformed DTD/entities.
     */
    suspend fun inspectWorkspace(workspaceDir: File): ParsedEpubMetadata =
        withContext(Dispatchers.IO) {
            val opfRel = resolveOpfRelativePath(workspaceDir)
            val opfFile = safeResolve(workspaceDir, opfRel)
            val opfDirRel = opfRel.substringBeforeLast('/', "")

            var title = "Untitled Book"
            val authors = mutableListOf<String>()
            var publisher = ""
            var language = "en"
            var isbn = ""
            var description = ""
            var series = ""
            var seriesIndex: Double? = null
            val tags = mutableListOf<String>()
            var coverMetaId: String? = null
            var coverHref: String? = null
            var guideCoverHref: String? = null
            val manifestHrefById = mutableMapOf<String, String>()
            val manifestMediaTypeById = mutableMapOf<String, String>()
            val spineIds = mutableListOf<String>()
            val collectionRefines = mutableMapOf<String, String>()

            var domParsed = false
            if (opfFile.exists()) {
                val doc = parseXmlSafely(opfFile)
                if (doc != null) {
                    domParsed = true
                    val allElements = doc.getElementsByTagName("*")
                    for (i in 0 until allElements.length) {
                        val el = allElements.item(i) as? org.w3c.dom.Element ?: continue
                        val localName = (el.localName ?: el.tagName.substringAfter(':')).lowercase()
                        val text = el.textContent?.trim().orEmpty()
                        when (localName) {
                            "title" -> if (text.isNotBlank() && title == "Untitled Book") title = text
                            "creator" -> if (text.isNotBlank()) authors += text
                            "publisher" -> if (text.isNotBlank() && publisher.isBlank()) publisher = text
                            "language" -> if (text.isNotBlank()) language = text
                            "description" -> if (text.isNotBlank() && description.isBlank()) description = text
                            "subject" -> if (text.isNotBlank()) tags += text
                            "identifier" -> {
                                val scheme = el.getAttribute("opf:scheme")
                                    .ifBlank { el.getAttributeNS("http://www.idpf.org/2007/opf", "scheme") }
                                    .ifBlank { el.getAttribute("scheme") }
                                if (scheme.equals("ISBN", ignoreCase = true) ||
                                    text.startsWith("urn:isbn:", ignoreCase = true) ||
                                    text.replace("-", "").length in listOf(10, 13)
                                ) {
                                    isbn = text.removePrefix("urn:isbn:").removePrefix("URN:ISBN:")
                                }
                            }
                            "meta" -> {
                                val metaName = el.getAttribute("name")
                                val metaContent = el.getAttribute("content")
                                val prop = el.getAttribute("property")
                                val idAttr = el.getAttribute("id")
                                when {
                                    metaName.equals("cover", ignoreCase = true) -> {
                                        if (metaContent.isNotBlank()) coverMetaId = metaContent
                                    }
                                    metaName.equals("calibre:series", ignoreCase = true) -> {
                                        if (metaContent.isNotBlank()) series = metaContent
                                    }
                                    metaName.equals("calibre:series_index", ignoreCase = true) -> {
                                        seriesIndex = metaContent.toDoubleOrNull()
                                    }
                                    prop.equals("belongs-to-collection", ignoreCase = true) -> {
                                        if (text.isNotBlank() && series.isBlank()) {
                                            series = text
                                            if (idAttr.isNotBlank()) collectionRefines["#$idAttr"] = text
                                        }
                                    }
                                    prop.equals("group-position", ignoreCase = true) -> {
                                        val refines = el.getAttribute("refines")
                                        if (collectionRefines.containsKey(refines) || seriesIndex == null) {
                                            seriesIndex = text.toDoubleOrNull() ?: seriesIndex
                                        }
                                    }
                                }
                            }
                            "item" -> {
                                val id = el.getAttribute("id")
                                val rawHref = el.getAttribute("href")
                                val mediaType = el.getAttribute("media-type")
                                val props = el.getAttribute("properties")
                                if (id.isNotBlank() && rawHref.isNotBlank()) {
                                    val decodedHref = decodeUriPath(rawHref)
                                    manifestHrefById[id] = decodedHref
                                    manifestMediaTypeById[id] = mediaType
                                    if (props.split(Regex("\\s+")).any { it == "cover-image" }) {
                                        coverHref = decodedHref
                                    }
                                }
                            }
                            "itemref" -> {
                                val idref = el.getAttribute("idref")
                                if (idref.isNotBlank()) spineIds += idref
                            }
                            "reference" -> {
                                val refType = el.getAttribute("type")
                                val rawHref = el.getAttribute("href")
                                if (refType.equals("cover", ignoreCase = true) && rawHref.isNotBlank()) {
                                    guideCoverHref = decodeUriPath(rawHref)
                                }
                            }
                        }
                    }
                }

                // Fallback PullParser pass if DOM parser failed or returned empty manifest/title
                if (!domParsed || (title == "Untitled Book" && manifestHrefById.isEmpty())) {
                    runCatching {
                        FileInputStream(opfFile).use { stream ->
                            val parser = Xml.newPullParser()
                            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                            parser.setInput(stream, null)
                            var event = parser.eventType
                            while (event != XmlPullParser.END_DOCUMENT) {
                                if (event == XmlPullParser.START_TAG) {
                                    val tag = parser.name.substringAfter(':').lowercase()
                                    when (tag) {
                                        "title" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank() && title == "Untitled Book") title = t
                                        }
                                        "creator" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank()) authors += t
                                        }
                                        "publisher" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank() && publisher.isBlank()) publisher = t
                                        }
                                        "language" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank()) language = t
                                        }
                                        "description" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank() && description.isBlank()) description = t
                                        }
                                        "subject" -> {
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (t.isNotBlank()) tags += t
                                        }
                                        "identifier" -> {
                                            val scheme = parser.getAttributeValue(null, "opf:scheme")
                                                ?: parser.getAttributeValue(null, "scheme").orEmpty()
                                            val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                            if (scheme.equals("ISBN", ignoreCase = true) ||
                                                t.startsWith("urn:isbn:", ignoreCase = true) ||
                                                t.replace("-", "").length in listOf(10, 13)
                                            ) {
                                                isbn = t.removePrefix("urn:isbn:").removePrefix("URN:ISBN:")
                                            }
                                        }
                                        "meta" -> {
                                            val metaName = parser.getAttributeValue(null, "name").orEmpty()
                                            val metaContent = parser.getAttributeValue(null, "content").orEmpty()
                                            val prop = parser.getAttributeValue(null, "property").orEmpty()
                                            when {
                                                metaName.equals("cover", ignoreCase = true) && metaContent.isNotBlank() ->
                                                    coverMetaId = metaContent
                                                metaName.equals("calibre:series", ignoreCase = true) && metaContent.isNotBlank() ->
                                                    series = metaContent
                                                metaName.equals("calibre:series_index", ignoreCase = true) ->
                                                    seriesIndex = metaContent.toDoubleOrNull()
                                                prop.equals("belongs-to-collection", ignoreCase = true) -> {
                                                    val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                                    if (t.isNotBlank() && series.isBlank()) series = t
                                                }
                                                prop.equals("group-position", ignoreCase = true) -> {
                                                    val t = runCatching { parser.nextText().trim() }.getOrDefault("")
                                                    seriesIndex = t.toDoubleOrNull() ?: seriesIndex
                                                }
                                            }
                                        }
                                        "item" -> {
                                            val id = parser.getAttributeValue(null, "id").orEmpty()
                                            val rawHref = parser.getAttributeValue(null, "href").orEmpty()
                                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                                            val props = parser.getAttributeValue(null, "properties").orEmpty()
                                            if (id.isNotBlank() && rawHref.isNotBlank()) {
                                                val decoded = decodeUriPath(rawHref)
                                                manifestHrefById[id] = decoded
                                                manifestMediaTypeById[id] = mediaType
                                                if (props.split(Regex("\\s+")).any { it == "cover-image" }) {
                                                    coverHref = decoded
                                                }
                                            }
                                        }
                                        "itemref" -> {
                                            val idref = parser.getAttributeValue(null, "idref").orEmpty()
                                            if (idref.isNotBlank() && idref !in spineIds) spineIds += idref
                                        }
                                    }
                                }
                                event = parser.next()
                            }
                        }
                    }
                }
            }

            if (coverHref == null && coverMetaId != null) {
                coverHref = manifestHrefById[coverMetaId]
                    ?: manifestHrefById.entries.firstOrNull { it.key.equals(coverMetaId, ignoreCase = true) }?.value
            }
            if (coverHref == null) {
                // Fallback: look for an image manifest item named cover
                coverHref = manifestHrefById.entries.firstOrNull { (id, href) ->
                    val mt = manifestMediaTypeById[id].orEmpty()
                    mt.startsWith("image/", ignoreCase = true) &&
                        (id.contains("cover", ignoreCase = true) || href.contains("cover", ignoreCase = true))
                }?.value
            }
            if (coverHref == null && guideCoverHref != null) {
                // If guide cover is already an image, use directly; if XHTML, ignore
                val ext = guideCoverHref!!.substringAfterLast('.', "").lowercase()
                if (ext in setOf("jpg", "jpeg", "png", "webp", "gif")) {
                    coverHref = guideCoverHref
                }
            }
            val resolvedCoverRel = coverHref?.let { combineRelativePath(opfDirRel, it) }

            var wordCount = 0
            for (idref in spineIds) {
                val href = manifestHrefById[idref] ?: continue
                val chapterRel = combineRelativePath(opfDirRel, href)
                val chapterFile = runCatching { safeResolve(workspaceDir, chapterRel) }.getOrNull()
                if (chapterFile != null && chapterFile.exists()) {
                    val plain = chapterFile.readText(Charsets.UTF_8)
                        .replace(Regex("<[^>]+>"), " ")
                        .trim()
                    if (plain.isNotEmpty()) {
                        wordCount += plain.split(Regex("\\s+")).count { it.isNotBlank() }
                    }
                }
            }

            ParsedEpubMetadata(
                title = title,
                authors = authors.distinct().ifEmpty { listOf("Unknown Author") },
                publisher = publisher,
                language = language.ifBlank { "en" },
                isbn = isbn,
                description = description,
                tags = tags.distinct().take(30),
                series = series,
                seriesIndex = seriesIndex,
                opfRelativePath = opfRel,
                coverRelativePath = resolvedCoverRel,
                chapterCount = spineIds.size,
                wordCount = wordCount
            )
        }

    /**
     * Downsamples an extracted cover image using BitmapFactory.Options.inSampleSize
     * (max ~600px width) before saving to covers/{bookId}.jpg to prevent OOM crashes.
     */
    suspend fun extractDownsampledCover(
        sourceFile: File,
        bookId: String,
        maxWidthPx: Int = 600
    ): String? = withContext(Dispatchers.IO) {
        if (!sourceFile.exists()) return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            FileInputStream(sourceFile).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= maxWidthPx) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = FileInputStream(sourceFile).use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return@withContext null

            val finalBitmap = if (decoded.width > maxWidthPx) {
                val targetHeight = (decoded.height.toFloat() * maxWidthPx / decoded.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, maxWidthPx, targetHeight, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val outCover = getCoverFile(bookId)
            FileOutputStream(outCover).use { fos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 86, fos)
            }
            finalBitmap.recycle()
            outCover.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    suspend fun saveDownsampledCoverFromUri(
        uri: Uri,
        bookId: String,
        maxWidthPx: Int = 600
    ): String? = withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "cover_import_$bookId.tmp")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            } ?: return@withContext null
            extractDownsampledCover(temp, bookId, maxWidthPx)
        } finally {
            temp.delete()
        }
    }

    /**
     * Computes SHA-256 hex digest of an EPUB file.
     */
    suspend fun computeFileSha256(file: File): String = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(8192)
            var read = fis.read(buf)
            while (read != -1) {
                md.update(buf, 0, read)
                read = fis.read(buf)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Creates a complete, valid EPUB 3 starter book on-device so users can immediately
     * explore the Standalone EPUB Editor Studio, Check Book, Find & Replace, and Plugins.
     */
    suspend fun createStarterEpub(
        bookId: String,
        title: String,
        author: String,
        series: String = "",
        tags: List<String> = listOf("editorial", "starter")
    ): File = withContext(Dispatchers.IO) {
        val workspace = getWorkspaceDir(bookId)
        if (workspace.exists()) workspace.deleteRecursively()
        File(workspace, "META-INF").mkdirs()
        File(workspace, "OEBPS/Text").mkdirs()
        File(workspace, "OEBPS/Styles").mkdirs()
        File(workspace, "OEBPS/Images").mkdirs()

        File(workspace, "mimetype").writeText(EPUB_MIMETYPE, Charsets.US_ASCII)

        File(workspace, "META-INF/container.xml").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """.trimIndent()
        )

        val coverBytes = generateArchivalCoverJpeg(title, author)
        File(workspace, "OEBPS/Images/cover.jpg").writeBytes(coverBytes)
        extractDownsampledCover(File(workspace, "OEBPS/Images/cover.jpg"), bookId)

        File(workspace, "OEBPS/Styles/studio.css").writeText(
            """
            body {
              font-family: Georgia, "Times New Roman", serif;
              line-height: 1.65;
              margin: 1.4em;
              color: #1E1916;
              background-color: #FBF8F3;
            }
            h1, h2 {
              font-weight: 600;
              color: #9E4223;
              margin-top: 1.2em;
              margin-bottom: 0.5em;
            }
            p {
              text-indent: 1.2em;
              margin: 0.5em 0;
            }
            nav.inline-toc {
              border-left: 3px solid #9E4223;
              padding: 0.75em 1em;
              margin: 1em 0;
              background: #F4EEE4;
            }
            nav.inline-toc ol {
              margin: 0.4em 0 0 1.2em;
            }
            .unused-legacy-banner {
              letter-spacing: 0.08em;
            }
            """.trimIndent()
        )

        File(workspace, "OEBPS/Text/nav.xhtml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE html>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en">
            <head>
              <title>Table of Contents</title>
              <link rel="stylesheet" type="text/css" href="../Styles/studio.css"/>
            </head>
            <body>
              <nav epub:type="toc" id="toc">
                <h1>Contents</h1>
                <ol>
                  <li><a href="chapter01.xhtml">Chapter I: The Archivist's Desk</a></li>
                  <li><a href="chapter02.xhtml">Chapter II: Typography and Craft</a></li>
                </ol>
              </nav>
            </body>
            </html>
            """.trimIndent()
        )

        val safeTitle = escapeXml(title)
        val safeAuthor = escapeXml(author)

        File(workspace, "OEBPS/Text/chapter01.xhtml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en">
            <head>
              <title>$safeTitle — Chapter I</title>
              <link rel="stylesheet" type="text/css" href="../Styles/studio.css"/>
            </head>
            <body>
              <h1>Chapter I: The Archivist's Desk</h1>
              <p>"Every great digital library," noted $safeAuthor, "begins with clean metadata and careful typography--even on a pocket screen."</p>
              <p>Open the File Tree to inspect XHTML chapters, stylesheets, fonts, and the OPF package manifest. Run Check Book or Smarten Punctuation to see automated diagnostics and DOM-safe polish in action...</p>
            </body>
            </html>
            """.trimIndent()
        )

        File(workspace, "OEBPS/Text/chapter02.xhtml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en">
            <head>
              <title>$safeTitle — Chapter II</title>
              <link rel="stylesheet" type="text/css" href="../Styles/studio.css"/>
            </head>
            <body>
              <h1>Chapter II: Typography and Craft</h1>
              <p>Use Apply CSS to All Chapters from any stylesheet, insert an Inline Table of Contents at your cursor, or run multi-file Regex Find and Replace across the entire volume.</p>
              <h2>Notes on Preservation</h2>
              <p>When saved, Folio Studio repacks your archive with a spec-compliant uncompressed mimetype entry so it opens cleanly in Calibre, Kobo, Kindle, and Apple Books.</p>
            </body>
            </html>
            """.trimIndent()
        )

        val subjectsXml = tags.joinToString("\n") { "    <dc:subject>${escapeXml(it)}</dc:subject>" }
        val seriesMeta = if (series.isNotBlank()) {
            """    <meta name="calibre:series" content="${escapeXml(series)}"/>"""
        } else ""

        File(workspace, "OEBPS/content.opf").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="bookid">urn:uuid:$bookId</dc:identifier>
                <dc:title>$safeTitle</dc:title>
                <dc:creator>$safeAuthor</dc:creator>
                <dc:language>en</dc:language>
                <dc:publisher>Folio Studio Press</dc:publisher>
                <dc:description>Editable EPUB 3 edition managed in Folio Studio.</dc:description>
            $subjectsXml
                <meta name="cover" content="cover-image"/>
            $seriesMeta
              </metadata>
              <manifest>
                <item id="nav" href="Text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="style-studio" href="Styles/studio.css" media-type="text/css"/>
                <item id="cover-image" href="Images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
                <item id="ch01" href="Text/chapter01.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch02" href="Text/chapter02.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch01"/>
                <itemref idref="ch02"/>
              </spine>
            </package>
            """.trimIndent()
        )

        repackWorkspaceToEpub(workspace, getBookFile(bookId))
    }

    private fun generateArchivalCoverJpeg(title: String, author: String): ByteArray {
        val width = 480
        val height = 720
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(Color.parseColor("#8A381D"), Color.parseColor("#47241A")),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Inner brass frame
        val borderPaint = Paint().apply {
            color = Color.parseColor("#E0B054")
            style = Paint.Style.STROKE
            strokeWidth = 4f
            isAntiAlias = true
        }
        canvas.drawRect(32f, 36f, width - 32f, height - 36f, borderPaint)

        // Subtle spine crease
        val spinePaint = Paint().apply {
            color = Color.argb(60, 0, 0, 0)
        }
        canvas.drawRect(0f, 0f, 20f, height.toFloat(), spinePaint)

        val titlePaint = Paint().apply {
            color = Color.parseColor("#FBF8F3")
            textSize = 42f
            isAntiAlias = true
            isFakeBoldText = true
        }
        val words = title.split(" ")
        var y = 180f
        var line = ""
        for (w in words) {
            val candidate = if (line.isEmpty()) w else "$line $w"
            if (titlePaint.measureText(candidate) > width - 110f && line.isNotEmpty()) {
                canvas.drawText(line, 56f, y, titlePaint)
                y += 54f
                line = w
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) canvas.drawText(line, 56f, y, titlePaint)

        val authorPaint = Paint().apply {
            color = Color.parseColor("#E0B054")
            textSize = 26f
            isAntiAlias = true
        }
        canvas.drawText(author.take(32), 56f, height - 110f, authorPaint)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    companion object {
        const val EPUB_MIMETYPE = "application/epub+zip"
        // Exact IEEE 802.3 CRC-32 for ASCII "application/epub+zip" (20 bytes)
        val EPUB_MIMETYPE_CRC32: Long = CRC32().apply {
            update(EPUB_MIMETYPE.toByteArray(Charsets.US_ASCII))
        }.value // 0x2cab616fL

        fun safeResolve(workspaceDir: File, relativePath: String): File {
            val clean = relativePath.replace("\\", "/").trimStart('/')
            val target = File(workspaceDir, clean)
            val canonicalRoot = workspaceDir.canonicalPath + File.separator
            if (!target.canonicalPath.startsWith(canonicalRoot) &&
                target.canonicalPath != workspaceDir.canonicalPath
            ) {
                throw SecurityException("Path traversal blocked: $relativePath")
            }
            return target
        }

        fun decodeUriPath(raw: String): String {
            return runCatching {
                java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(raw)
        }

        fun combineRelativePath(baseDir: String, href: String): String {
            val cleanedHref = decodeUriPath(href.substringBefore('#').substringBefore('?'))
            val combined = if (baseDir.isBlank()) cleanedHref else "$baseDir/$cleanedHref"
            val parts = mutableListOf<String>()
            for (seg in combined.split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts += seg
                }
            }
            return parts.joinToString("/")
        }

        fun computeRelativeHref(fromFileRel: String, toFileRel: String): String {
            val fromParts = fromFileRel.substringBeforeLast('/', "")
                .split('/').filter { it.isNotEmpty() }
            val toParts = toFileRel.split('/').filter { it.isNotEmpty() }
            var common = 0
            while (common < fromParts.size && common < toParts.size && fromParts[common] == toParts[common]) {
                common++
            }
            val ups = List(fromParts.size - common) { ".." }
            val remainder = toParts.drop(common)
            return (ups + remainder).joinToString("/")
        }

        /**
         * Creates an XXE-hardened DocumentBuilderFactory disabling external entity resolution.
         */
        fun newSafeDocumentBuilderFactory(): DocumentBuilderFactory {
            val dbf = DocumentBuilderFactory.newInstance()
            dbf.isNamespaceAware = true
            dbf.isExpandEntityReferences = false
            dbf.isXIncludeAware = false
            listOf(
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
            ).forEach { (feature, value) ->
                runCatching { dbf.setFeature(feature, value) }
            }
            return dbf
        }

        fun parseXmlSafely(file: File): Document? {
            return try {
                FileInputStream(file).use { parseXmlSafely(it) }
            } catch (_: Exception) {
                null
            }
        }

        fun parseXmlSafely(inputStream: InputStream): Document? {
            return try {
                val builder = newSafeDocumentBuilderFactory().newDocumentBuilder()
                builder.setEntityResolver { _, _ ->
                    org.xml.sax.InputSource(java.io.StringReader(""))
                }
                builder.parse(inputStream)
            } catch (_: Exception) {
                null
            }
        }

        fun escapeXml(input: String): String = input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}

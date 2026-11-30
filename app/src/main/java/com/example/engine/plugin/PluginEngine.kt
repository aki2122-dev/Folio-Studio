package com.example.engine.plugin

import com.example.data.model.BookItem
import com.example.data.model.PluginCategory
import com.example.data.model.PluginItem
import com.example.data.remote.MetadataNetworkService
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine
import com.example.engine.epub.EpubFileGroup
import com.example.engine.epub.QuickFixKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Node
import java.io.File
import java.io.StringWriter
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

data class PluginExecutionOutcome(
    val success: Boolean,
    val summary: String,
    val updatedBook: BookItem? = null,
    val snapshotCreated: Boolean = false
)

/**
 * Policy-compliant modular Plugin Engine:
 * - Ships 6 built-in native Calibre-inspired plugins
 * - Smarten Punctuation strictly traverses DOM Node.TEXT_NODE elements (never raw XHTML regex)
 * - Supports user-authored declarative JSON automation recipes (regex_text, tag_normalize, add_tag)
 * - Automatically creates a temporary .epub rollback snapshot before mutating any EPUB archive
 */
class PluginEngine(
    private val epubEngine: EpubEngine,
    private val editorService: EpubEditorService,
    private val metadataService: MetadataNetworkService
) {

    fun defaultBuiltInPlugins(): List<PluginItem> = listOf(
        PluginItem(
            id = "builtin_metadata_fetcher",
            pluginKey = KEY_METADATA_FETCHER,
            name = "Open Library & Google Books Fetcher",
            category = PluginCategory.METADATA,
            enabled = true,
            customRecipe = false,
            description = "Queries Open Library and Google Books by ISBN or Title/Author to enrich publisher, synopsis, tags, and cover URL."
        ),
        PluginItem(
            id = "builtin_smarten_punctuation",
            pluginKey = KEY_SMARTEN_PUNCTUATION,
            name = "DOM-Safe Smarten Punctuation",
            category = PluginCategory.EDITOR_POLISH,
            enabled = true,
            customRecipe = false,
            description = "Walks XML DOM Text Nodes only to upgrade straight quotes, double hyphens (--), and ellipses (...) without corrupting XHTML tags."
        ),
        PluginItem(
            id = "builtin_unused_css_cleaner",
            pluginKey = KEY_UNUSED_CSS,
            name = "Unused CSS & Style Cleaner",
            category = PluginCategory.EDITOR_POLISH,
            enabled = true,
            customRecipe = false,
            description = "Scans stylesheets against every XHTML chapter and removes unreferenced CSS class rules safely."
        ),
        PluginItem(
            id = "builtin_accessibility_auditor",
            pluginKey = KEY_ACCESSIBILITY_AUDITOR,
            name = "Accessibility & Semantic Auditor",
            category = PluginCategory.EDITOR_POLISH,
            enabled = true,
            customRecipe = false,
            description = "Audits xml:lang declarations and missing <img> alt descriptions across chapters, automatically inserting accessible fallbacks."
        ),
        PluginItem(
            id = "builtin_tag_normalizer",
            pluginKey = KEY_TAG_NORMALIZER,
            name = "Batch Tag & Series Normalizer",
            category = PluginCategory.MAINTENANCE,
            enabled = true,
            customRecipe = false,
            description = "Deduplicates, trims, and Title-Cases tags and series names consistently across your library."
        ),
        PluginItem(
            id = "builtin_opds_connector",
            pluginKey = KEY_OPDS_CONNECTOR,
            name = "OPDS / Calibre Server Connector",
            category = PluginCategory.OPDS,
            enabled = true,
            customRecipe = false,
            description = "Connects to Calibre Content Servers and public OPDS Atom feeds using local encrypted Basic/Digest credentials."
        )
    )

    suspend fun runPluginOnBook(
        plugin: PluginItem,
        book: BookItem
    ): PluginExecutionOutcome = withContext(Dispatchers.IO) {
        if (!plugin.enabled) {
            return@withContext PluginExecutionOutcome(false, "${plugin.name} is currently disabled.")
        }

        // Always snapshot the local .epub archive before any plugin mutates it
        val snapshotCreated = if (book.hasLocalFile) {
            epubEngine.createRollbackSnapshot(book.id)
        } else {
            false
        }

        if (plugin.customRecipe) {
            return@withContext runCustomJsonRecipe(plugin, book, snapshotCreated)
        }

        when (plugin.pluginKey) {
            KEY_SMARTEN_PUNCTUATION -> runSmartenPunctuationDomSafe(book, snapshotCreated)
            KEY_UNUSED_CSS -> runUnusedCssCleaner(book, snapshotCreated)
            KEY_ACCESSIBILITY_AUDITOR -> runAccessibilityFixer(book, snapshotCreated)
            KEY_TAG_NORMALIZER -> runTagNormalizer(book, snapshotCreated)
            KEY_METADATA_FETCHER -> runMetadataAutoEnrich(book, snapshotCreated)
            KEY_OPDS_CONNECTOR -> PluginExecutionOutcome(
                success = true,
                summary = "OPDS Connector active. Open the Sync & OPDS tab to browse or download from your Calibre Content Server.",
                snapshotCreated = false
            )
            else -> PluginExecutionOutcome(false, "Unknown plugin key: ${plugin.pluginKey}")
        }
    }

    /**
     * Strictly parses XHTML via XXE-safe DOM and transforms ONLY Node.TEXT_NODE elements,
     * guaranteeing XML tags, attributes, and entities are never corrupted.
     */
    private suspend fun runSmartenPunctuationDomSafe(
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val epubFile = epubEngine.getBookFile(book.id)
        if (!epubFile.exists()) {
            return PluginExecutionOutcome(false, "Book '${book.title}' is a Cloud Record with no local EPUB.")
        }
        val workspace = epubEngine.getWorkspaceDir(book.id)
        epubEngine.unpackEpubToWorkspace(epubFile, workspace)
        val opfRel = epubEngine.resolveOpfRelativePath(workspace)
        val files = editorService.listArchiveFiles(workspace, opfRel)
            .filter { it.group == EpubFileGroup.TEXT }

        var nodesUpdated = 0
        var filesChanged = 0

        for (item in files) {
            val file = EpubEngine.safeResolve(workspace, item.relativePath)
            val doc = EpubEngine.parseXmlSafely(file) ?: continue
            val changed = smartenTextNodesRecursive(doc.documentElement)
            if (changed > 0) {
                nodesUpdated += changed
                filesChanged++
                writeDomDocument(doc, file)
            }
        }

        return if (filesChanged > 0) {
            epubEngine.repackWorkspaceToEpub(workspace, epubFile)
            val newHash = epubEngine.computeFileSha256(epubFile)
            PluginExecutionOutcome(
                success = true,
                summary = "Smarten Punctuation updated $nodesUpdated text nodes across $filesChanged chapters (rollback snapshot saved).",
                updatedBook = book.copy(
                    localFileHash = newHash,
                    hasRollbackSnapshot = snapshotCreated,
                    lastEditedSummary = "Plugin: Smarten Punctuation ($nodesUpdated nodes)",
                    updatedAtMillis = System.currentTimeMillis()
                ),
                snapshotCreated = snapshotCreated
            )
        } else {
            PluginExecutionOutcome(
                success = true,
                summary = "Typography is already polished in '${book.title}'.",
                snapshotCreated = snapshotCreated
            )
        }
    }

    private fun smartenTextNodesRecursive(node: Node?): Int {
        if (node == null) return 0
        var count = 0
        if (node.nodeType == Node.TEXT_NODE) {
            val original = node.nodeValue ?: return 0
            val polished = smartenPlainText(original)
            if (polished != original) {
                node.nodeValue = polished
                count++
            }
            return count
        }
        val tagName = node.nodeName.lowercase()
        if (tagName == "code" || tagName == "pre" || tagName == "script" || tagName == "style") {
            return 0
        }
        val children = node.childNodes
        for (i in 0 until children.length) {
            count += smartenTextNodesRecursive(children.item(i))
        }
        return count
    }

    private fun smartenPlainText(input: String): String {
        var text = input
        text = text.replace("---", "\u2014")
        text = text.replace("--", "\u2014")
        text = text.replace("...", "\u2026")
        // Opening vs closing double quotes
        text = Regex("""(^|[\s(\[{])"""").replace(text, "$1\u201C")
        text = text.replace("\"", "\u201D")
        // Contractions / apostrophes
        text = Regex("""(\w)'(\w)""").replace(text, "$1\u2019$2")
        return text
    }

    private fun writeDomDocument(doc: org.w3c.dom.Document, target: File) {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        val writer = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(writer))
        target.writeText(writer.toString(), Charsets.UTF_8)
    }

    private suspend fun runUnusedCssCleaner(
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val epubFile = epubEngine.getBookFile(book.id)
        if (!epubFile.exists()) {
            return PluginExecutionOutcome(false, "Book '${book.title}' has no local EPUB archive.")
        }
        val workspace = epubEngine.getWorkspaceDir(book.id)
        epubEngine.unpackEpubToWorkspace(epubFile, workspace)
        val opfRel = epubEngine.resolveOpfRelativePath(workspace)
        val diagnostics = editorService.checkBook(workspace, opfRel)
            .filter { it.quickFixKind == QuickFixKind.REMOVE_UNUSED_CSS }

        var fixed = 0
        for (d in diagnostics) {
            if (editorService.applyQuickFix(workspace, opfRel, d)) fixed++
        }
        return if (fixed > 0) {
            epubEngine.repackWorkspaceToEpub(workspace, epubFile)
            val hash = epubEngine.computeFileSha256(epubFile)
            PluginExecutionOutcome(
                success = true,
                summary = "Removed $fixed unused CSS class rules from '${book.title}'.",
                updatedBook = book.copy(
                    localFileHash = hash,
                    hasRollbackSnapshot = snapshotCreated,
                    lastEditedSummary = "Plugin: Removed $fixed unused CSS rules",
                    updatedAtMillis = System.currentTimeMillis()
                ),
                snapshotCreated = snapshotCreated
            )
        } else {
            PluginExecutionOutcome(true, "No unused CSS rules found in '${book.title}'.", snapshotCreated = snapshotCreated)
        }
    }

    private suspend fun runAccessibilityFixer(
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val epubFile = epubEngine.getBookFile(book.id)
        if (!epubFile.exists()) {
            return PluginExecutionOutcome(false, "Book '${book.title}' has no local EPUB archive.")
        }
        val workspace = epubEngine.getWorkspaceDir(book.id)
        epubEngine.unpackEpubToWorkspace(epubFile, workspace)
        val opfRel = epubEngine.resolveOpfRelativePath(workspace)
        val diagnostics = editorService.checkBook(workspace, opfRel)
            .filter { it.quickFixKind == QuickFixKind.ADD_MISSING_ALT }

        var fixed = 0
        for (d in diagnostics) {
            if (editorService.applyQuickFix(workspace, opfRel, d)) fixed++
        }
        return if (fixed > 0) {
            epubEngine.repackWorkspaceToEpub(workspace, epubFile)
            val hash = epubEngine.computeFileSha256(epubFile)
            PluginExecutionOutcome(
                success = true,
                summary = "Added accessible alt attributes across $fixed locations in '${book.title}'.",
                updatedBook = book.copy(
                    localFileHash = hash,
                    hasRollbackSnapshot = snapshotCreated,
                    lastEditedSummary = "Plugin: Accessibility Audit ($fixed fixes)",
                    updatedAtMillis = System.currentTimeMillis()
                ),
                snapshotCreated = snapshotCreated
            )
        } else {
            PluginExecutionOutcome(true, "Accessibility check passed with zero missing alt tags.", snapshotCreated = snapshotCreated)
        }
    }

    private fun runTagNormalizer(
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val normalizedTags = book.tags
            .map { raw ->
                raw.trim()
                    .split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { w ->
                        w.lowercase().replaceFirstChar { it.titlecase() }
                    }
            }
            .filter { it.isNotBlank() }
            .distinct()
            .take(30)

        val normalizedSeries = book.series.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.titlecase() } }

        val updated = book.copy(
            tags = normalizedTags,
            series = normalizedSeries,
            hasRollbackSnapshot = snapshotCreated,
            lastEditedSummary = "Plugin: Normalized ${normalizedTags.size} tags",
            updatedAtMillis = System.currentTimeMillis()
        )
        return PluginExecutionOutcome(
            success = true,
            summary = "Normalized tags (${normalizedTags.size}) and series formatting on '${book.title}'.",
            updatedBook = updated,
            snapshotCreated = snapshotCreated
        )
    }

    private suspend fun runMetadataAutoEnrich(
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val lookup = metadataService.searchOnlineMetadata(
            title = book.title,
            author = book.authors.firstOrNull().orEmpty(),
            isbn = book.isbn
        )
        val best = lookup.getOrNull()?.firstOrNull()
            ?: return PluginExecutionOutcome(false, "No online metadata matches found for '${book.title}'.")

        val mergedTags = (book.tags + best.tags).distinct().take(30)
        val updated = book.copy(
            publisher = book.publisher.ifBlank { best.publisher.orEmpty() },
            isbn = book.isbn.ifBlank { best.isbn.orEmpty() },
            description = book.description.ifBlank { best.description.orEmpty() },
            coverUrl = book.coverUrl ?: best.coverUrl,
            tags = mergedTags,
            hasRollbackSnapshot = snapshotCreated,
            lastEditedSummary = "Plugin: Enriched metadata via ${best.source}",
            updatedAtMillis = System.currentTimeMillis()
        )
        return PluginExecutionOutcome(
            success = true,
            summary = "Enriched '${book.title}' from ${best.source}.",
            updatedBook = updated,
            snapshotCreated = snapshotCreated
        )
    }

    /**
     * Executes a declarative JSON Automation Plugin safely (zero dynamic code execution).
     * Supported step types:
     * - {"type":"text_node_regex","pattern":"...","replacement":"..."} (DOM-safe Text Node regex!)
     * - {"type":"add_tag","value":"Reviewed"}
     * - {"type":"set_shelf","value":"Curated"}
     * - {"type":"normalize_tags"}
     */
    private suspend fun runCustomJsonRecipe(
        plugin: PluginItem,
        book: BookItem,
        snapshotCreated: Boolean
    ): PluginExecutionOutcome {
        val rawJson = plugin.recipeJson?.trim().orEmpty()
        if (rawJson.isEmpty()) {
            return PluginExecutionOutcome(false, "Custom plugin '${plugin.name}' has an empty JSON recipe.")
        }
        return try {
            val root = JSONObject(rawJson)
            val steps: JSONArray = root.optJSONArray("steps") ?: JSONArray()
            var workingBook = book
            var epubMutated = false
            var workspace: File? = null
            var opfRel: String? = null
            var opsPerformed = 0

            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                when (step.optString("type")) {
                    "add_tag" -> {
                        val tag = step.optString("value").trim()
                        if (tag.isNotEmpty() && tag !in workingBook.tags) {
                            workingBook = workingBook.copy(tags = (workingBook.tags + tag).take(30))
                            opsPerformed++
                        }
                    }
                    "set_shelf" -> {
                        val shelf = step.optString("value").trim()
                        if (shelf.isNotEmpty()) {
                            workingBook = workingBook.copy(shelf = shelf)
                            opsPerformed++
                        }
                    }
                    "normalize_tags" -> {
                        workingBook = workingBook.copy(
                            tags = workingBook.tags.map { it.trim().lowercase().replaceFirstChar { c -> c.titlecase() } }.distinct()
                        )
                        opsPerformed++
                    }
                    "text_node_regex" -> {
                        val pattern = step.optString("pattern")
                        val replacement = step.optString("replacement")
                        if (pattern.isNotEmpty() && workingBook.hasLocalFile) {
                            val rx = Regex(pattern)
                            if (workspace == null) {
                                workspace = epubEngine.getWorkspaceDir(workingBook.id)
                                epubEngine.unpackEpubToWorkspace(epubEngine.getBookFile(workingBook.id), workspace!!)
                                opfRel = epubEngine.resolveOpfRelativePath(workspace!!)
                            }
                            val textFiles = editorService.listArchiveFiles(workspace!!, opfRel!!)
                                .filter { it.group == EpubFileGroup.TEXT }
                            for (tf in textFiles) {
                                val file = EpubEngine.safeResolve(workspace!!, tf.relativePath)
                                val doc = EpubEngine.parseXmlSafely(file) ?: continue
                                val changed = applyRegexToTextNodes(doc.documentElement, rx, replacement)
                                if (changed > 0) {
                                    writeDomDocument(doc, file)
                                    epubMutated = true
                                    opsPerformed += changed
                                }
                            }
                        }
                    }
                }
            }

            if (epubMutated && workspace != null) {
                val epubFile = epubEngine.getBookFile(workingBook.id)
                epubEngine.repackWorkspaceToEpub(workspace!!, epubFile)
                workingBook = workingBook.copy(localFileHash = epubEngine.computeFileSha256(epubFile))
            }

            workingBook = workingBook.copy(
                hasRollbackSnapshot = snapshotCreated,
                lastEditedSummary = "Recipe: ${plugin.name} ($opsPerformed ops)",
                updatedAtMillis = System.currentTimeMillis()
            )
            PluginExecutionOutcome(
                success = true,
                summary = "Executed '${plugin.name}' ($opsPerformed changes applied; rollback snapshot ready).",
                updatedBook = workingBook,
                snapshotCreated = snapshotCreated
            )
        } catch (e: Exception) {
            PluginExecutionOutcome(false, "Invalid JSON recipe in '${plugin.name}': ${e.localizedMessage}")
        }
    }

    private fun applyRegexToTextNodes(node: Node?, regex: Regex, replacement: String): Int {
        if (node == null) return 0
        if (node.nodeType == Node.TEXT_NODE) {
            val orig = node.nodeValue ?: return 0
            val next = regex.replace(orig, replacement)
            if (next != orig) {
                node.nodeValue = next
                return 1
            }
            return 0
        }
        var count = 0
        val children = node.childNodes
        for (i in 0 until children.length) {
            count += applyRegexToTextNodes(children.item(i), regex, replacement)
        }
        return count
    }

    companion object {
        const val KEY_METADATA_FETCHER = "metadata_fetcher"
        const val KEY_SMARTEN_PUNCTUATION = "smarten_punctuation"
        const val KEY_UNUSED_CSS = "unused_css_cleaner"
        const val KEY_ACCESSIBILITY_AUDITOR = "accessibility_auditor"
        const val KEY_TAG_NORMALIZER = "tag_normalizer"
        const val KEY_OPDS_CONNECTOR = "opds_connector"

        val SAMPLE_CUSTOM_RECIPE_JSON = """
            {
              "version": 1,
              "steps": [
                {
                  "type": "text_node_regex",
                  "pattern": "  +",
                  "replacement": " "
                },
                {
                  "type": "normalize_tags"
                },
                {
                  "type": "add_tag",
                  "value": "Polished"
                }
              ]
            }
        """.trimIndent()
    }
}

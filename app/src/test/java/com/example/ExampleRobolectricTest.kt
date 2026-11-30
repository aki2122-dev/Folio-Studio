package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.engine.epub.DiagnosticSeverity
import com.example.engine.epub.EpubEditorService
import com.example.engine.epub.EpubEngine
import com.example.engine.epub.QuickFixKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Folio Studio", appName)
    }

    @Test
    fun `opf metadata recognizes calibre series and decoded paths`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = EpubEngine(context)
        val bookId = "test_${UUID.randomUUID()}"
        val workspace = engine.getWorkspaceDir(bookId)
        try {
            File(workspace, "META-INF").mkdirs()
            File(workspace, "OEBPS/Text Folder").mkdirs()
            File(workspace, "OEBPS/Images Folder").mkdirs()

            File(workspace, "META-INF/container.xml").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>""".trimIndent()
            )
            File(workspace, "OEBPS/Images Folder/my cover.jpg").writeBytes(byteArrayOf(1, 2, 3))
            File(workspace, "OEBPS/Text Folder/ch 1.xhtml").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                <head><title>Ch 1</title></head>
                <body><h1>Dawn</h1><p>Hello world reader test.</p></body>
                </html>""".trimIndent()
            )
            File(workspace, "OEBPS/content.opf").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                    <dc:title>Dune Test</dc:title>
                    <dc:creator opf:role="aut">Frank Herbert</dc:creator>
                    <dc:publisher>Chilton</dc:publisher>
                    <dc:identifier opf:scheme="ISBN">9780441172719</dc:identifier>
                    <dc:language>en</dc:language>
                    <dc:subject>Sci-Fi</dc:subject>
                    <meta name="calibre:series" content="Chronicles" />
                    <meta name="calibre:series_index" content="2.0" />
                    <meta name="cover" content="cover-img" />
                  </metadata>
                  <manifest>
                    <item id="cover-img" href="Images%20Folder/my%20cover.jpg" media-type="image/jpeg" />
                    <item id="ch1" href="Text%20Folder/ch%201.xhtml" media-type="application/xhtml+xml" />
                  </manifest>
                  <spine>
                    <itemref idref="ch1" />
                  </spine>
                </package>""".trimIndent()
            )

            val parsed = engine.inspectWorkspace(workspace)
            assertEquals("Dune Test", parsed.title)
            assertEquals(listOf("Frank Herbert"), parsed.authors)
            assertEquals("Chilton", parsed.publisher)
            assertEquals("9780441172719", parsed.isbn)
            assertEquals("Chronicles", parsed.series)
            assertEquals(2.0, parsed.seriesIndex)
            assertEquals("OEBPS/Images Folder/my cover.jpg", parsed.coverRelativePath)
            assertEquals(1, parsed.chapterCount)
        } finally {
            workspace.deleteRecursively()
        }
    }

    @Test
    fun `inline toc insertion protects prolog, detects duplicate, and check book catches broken xml`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = EpubEngine(context)
        val editor = EpubEditorService(context, engine)
        val bookId = "test_editor_${UUID.randomUUID()}"
        val epubFile = engine.createStarterEpub(bookId, "Sample Book", "Jane Doe")
        val workspace = engine.getWorkspaceDir(bookId)
        try {
            val opfRel = engine.resolveOpfRelativePath(workspace)
            val ch1 = File(workspace, "OEBPS/Text/chapter01.xhtml")
            val orig = ch1.readText(Charsets.UTF_8)

            val tocHtml = editor.buildInlineTocHtml(workspace, opfRel, "OEBPS/Text/chapter01.xhtml")

            // Cursor at 0 must still insert strictly inside <body>
            val firstInsert = editor.insertOrReplaceInlineToc(
                xhtmlContent = orig,
                cursorOffset = 0,
                tocHtml = tocHtml,
                replaceExisting = false
            )
            assertFalse(firstInsert.alreadyExists)
            assertTrue(firstInsert.updatedContent.trimStart().startsWith("<?xml"))
            assertTrue(firstInsert.updatedContent.indexOf("<nav class=\"inline-toc\"") > firstInsert.updatedContent.indexOf("<body"))

            // Second call must detect existing inline ToC
            val duplicateCheck = editor.insertOrReplaceInlineToc(
                xhtmlContent = firstInsert.updatedContent,
                cursorOffset = 0,
                tocHtml = tocHtml,
                replaceExisting = false
            )
            assertTrue(duplicateCheck.alreadyExists)

            // Write broken XML and verify Check Book flags an ERROR
            ch1.writeText(firstInsert.updatedContent.replace("</body>", "<unclosed></body>"))
            val diagnostics = editor.checkBook(workspace, opfRel)
            assertTrue(diagnostics.any { it.severity == DiagnosticSeverity.ERROR && it.relativePath == "OEBPS/Text/chapter01.xhtml" })

            // Verify unused CSS Quick Fix succeeds cleanly without hanging
            val cssFile = File(workspace, "OEBPS/Styles/studio.css")
            cssFile.appendText("\n.unused_demo_class { color: red; }\n")
            val cssDiagnostics = editor.checkBook(workspace, opfRel)
            val unusedDiag = cssDiagnostics.firstOrNull {
                it.quickFixKind == QuickFixKind.REMOVE_UNUSED_CSS && it.quickFixPayload == "unused_demo_class"
            }
            assertNotNull(unusedDiag)
            assertTrue(editor.applyQuickFix(workspace, opfRel, unusedDiag!!))
            assertFalse(cssFile.readText(Charsets.UTF_8).contains("unused_demo_class"))

            // Verify chapter list extraction for BookFlow Reader
            ch1.writeText(orig)
            val chapters = editor.extractChapterList(workspace, opfRel)
            assertTrue(chapters.size >= 2)

            // Verify revoke cover, revoke ToC, and delete file work cleanly
            assertTrue(editor.revokeCover(workspace, opfRel, bookId))
            assertTrue(editor.revokeTableOfContents(workspace, opfRel, "OEBPS/Text/nav.xhtml"))
            assertTrue(editor.deleteArchiveFile(workspace, opfRel, "OEBPS/Text/chapter02.xhtml", bookId).getOrDefault(false))
            assertFalse(File(workspace, "OEBPS/Text/chapter02.xhtml").exists())
        } finally {
            workspace.deleteRecursively()
            epubFile.delete()
        }
    }
}

package com.joger.bookfetcher.conversion

import com.adobe.epubcheck.api.EpubCheck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class DocToEpubConverterTest {

    /** Word 97-2003 file made with macOS `textutil -convert doc` from a small French HTML page. */
    private val sampleDoc = javaClass.getResourceAsStream("/fixtures/sample.doc")!!.readBytes()

    private val converter = DocToEpubConverter()

    private fun entries(epub: ByteArray): List<Pair<ZipEntry, String>> = ZipInputStream(ByteArrayInputStream(epub)).use { zip ->
        generateSequence { zip.nextEntry }.map { it to zip.readBytes().toString(Charsets.UTF_8) }.toList()
    }

    @Test
    fun `produces an EPUB that passes epubcheck`(@TempDir dir: File) {
        val file = File(dir, "book.epub").apply { writeBytes(converter.convert(sampleDoc, "https://example.org/a.doc", "Fallback")) }

        val messages = StringWriter()
        val result = EpubCheck(file, PrintWriter(messages)).doValidate()

        assertEquals(0, result, "epubcheck reported problems:\n$messages")
    }

    @Test
    fun `starts with an uncompressed mimetype entry`() {
        val (first, content) = entries(converter.convert(sampleDoc, "id", "Fallback")).first()

        assertEquals("mimetype", first.name)
        assertEquals(ZipEntry.STORED, first.method)
        assertEquals("application/epub+zip", content)
    }

    @Test
    fun `keeps the text, the formatting and the document metadata`() {
        val files = entries(converter.convert(sampleDoc, "id", "Les règles de test")).toMap { it.first.name }

        val content = files.getValue("OEBPS/content.xhtml")
        assertTrue(content.contains("Le fait social est "))
        assertTrue(content.contains("« voilà la règle »"))
        assertTrue(content.contains("é è à ç œ"))
        assertTrue(content.contains("""href="style.css""""))
        assertTrue(files.getValue("OEBPS/style.css").contains("font-weight:bold"), "bold style should be kept")

        val opf = files.getValue("OEBPS/content.opf")
        assertTrue(opf.contains("<dc:title>Les règles de test</dc:title>"), "the fallback title is used when the document has none")
        assertTrue(opf.contains("<dc:creator>Émile Testeur</dc:creator>"))
        assertTrue(opf.contains("<dc:language>en-US</dc:language>"), "language comes from the text runs")
    }

    @Test
    fun `derives a stable identifier from the source`() {
        fun identifier(source: String) = entries(converter.convert(sampleDoc, source, "x")).toMap { it.first.name }
            .getValue("OEBPS/content.opf")
            .substringAfter("<dc:identifier id=\"book-id\">").substringBefore("<")

        assertEquals(identifier("https://example.org/a.doc"), identifier("https://example.org/a.doc"))
        assertTrue(identifier("https://example.org/a.doc") != identifier("https://example.org/b.doc"))
    }

    @Test
    fun `rejects documents that are not Word 97-2003 files`() {
        assertThrows<ConversionException> { converter.convert("<html>404 Not Found</html>".toByteArray(), "id", "x") }
        assertThrows<ConversionException> { converter.convert(ByteArray(0), "id", "x") }
    }

    @Test
    fun `recognises heading styles, including the custom ones of UQAC documents`() {
        assertEquals(1, DocToEpubConverter.headingLevel("Titre niveau 1", 9))
        assertEquals(1, DocToEpubConverter.headingLevel("Niveau 1.3", 9))
        assertEquals(3, DocToEpubConverter.headingLevel("Niveau 3", 9))
        assertEquals(2, DocToEpubConverter.headingLevel("heading 2", 9))
        assertEquals(1, DocToEpubConverter.headingLevel("Title_st", 9))
        assertEquals(1, DocToEpubConverter.headingLevel("Titre", 9))
        assertEquals(3, DocToEpubConverter.headingLevel("Heading 6", 9))

        assertNull(DocToEpubConverter.headingLevel("Normal", 9))
        assertNull(DocToEpubConverter.headingLevel("Corps de texte", 9))
        assertNull(DocToEpubConverter.headingLevel(null, 9))

        assertEquals(2, DocToEpubConverter.headingLevel("Normal", 1), "an outline level wins over the style name")
    }

    private fun <K, V> List<Pair<ZipEntry, V>>.toMap(key: (Pair<ZipEntry, V>) -> K): Map<K, V> = associate { key(it) to it.second }
}

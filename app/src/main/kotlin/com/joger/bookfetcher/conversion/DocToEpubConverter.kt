package com.joger.bookfetcher.conversion

import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.HWPFDocumentCore
import org.apache.poi.hwpf.converter.WordToHtmlConverter
import org.apache.poi.hwpf.usermodel.Paragraph
import org.apache.poi.util.LocaleID
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

class ConversionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Converts Word 97-2003 (.doc) documents to EPUB 3 with Apache POI (HWPF), so they can be read on e-readers.
 *
 * Text, headings, bold/italic, footnotes and GIF/JPEG/PNG images are kept; other image formats
 * (WMF, EMF, PICT...) are not EPUB core media types and are dropped.
 */
class DocToEpubConverter {

    private class Image(val path: String, val bytes: ByteArray, val mediaType: String)

    private class Heading(val id: String, val text: String)

    /**
     * @param identifier stable identifier of the book (its source URL); the EPUB's unique id is derived from it.
     * @param fallbackTitle used when the document has no title metadata.
     */
    fun convert(doc: ByteArray, identifier: String, fallbackTitle: String): ByteArray {
        val word = try {
            HWPFDocument(ByteArrayInputStream(doc))
        } catch (e: Exception) {
            throw ConversionException("Not a readable Word 97-2003 document", e)
        }

        val images = mutableListOf<Image>()
        val html = try {
            toHtml(word, images)
        } catch (e: Exception) {
            throw ConversionException("Could not convert the Word document", e)
        }

        val language = dominantLanguage(word)
        val title = word.summaryInformation?.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle
        val author = word.summaryInformation?.author?.trim()?.takeIf { it.isNotEmpty() }

        val css = html.select("head style").joinToString("\n") { it.data() }
        val body = html.body()
        normalizeForXhtml(body)
        val headings = collectHeadings(body)

        return zipEpub(
            mapOf(
                "META-INF/container.xml" to CONTAINER_XML,
                "OEBPS/content.opf" to packageDocument(identifier, title, author, language, images),
                "OEBPS/nav.xhtml" to navDocument(title, language, headings),
                "OEBPS/style.css" to css,
                "OEBPS/content.xhtml" to contentDocument(title, language, html)
            ),
            images
        )
    }

    private fun toHtml(word: HWPFDocument, images: MutableList<Image>): Document {
        val dom = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val converter = HeadingAwareHtmlConverter(dom)
        converter.setPicturesManager { content, type, _, _, _ ->
            val mediaType = type.mime
            if (mediaType !in EPUB_IMAGE_TYPES) {
                null // dropped: not an EPUB core media type
            } else {
                val path = "images/image${images.size + 1}.${type.extension}"
                images += Image(path, content, mediaType)
                path
            }
        }
        converter.processDocument(word)

        val writer = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.METHOD, "html")
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        }.transform(DOMSource(converter.document), StreamResult(writer))
        return Jsoup.parse(writer.toString())
    }

    /** Turns POI's HTML 4 output into markup that is valid in EPUB 3 XHTML. */
    private fun normalizeForXhtml(body: Element) {
        body.select("a[name]").forEach { anchor ->
            val name = anchor.attr("name")
            anchor.removeAttr("name")
            if (!anchor.hasAttr("id") && name.isNotBlank()) anchor.attr("id", name)
        }
        body.select("img").forEach { img -> if (!img.hasAttr("alt")) img.attr("alt", "") }
        // Ids must be unique and must not contain whitespace.
        val seen = mutableSetOf<String>()
        body.select("[id]").forEach { element ->
            val id = element.id().replace(Regex("\\s+"), "_")
            if (id.isEmpty() || !seen.add(id)) element.removeAttr("id") else element.attr("id", id)
        }
    }

    /**
     * Table of contents entries. A title split over consecutive headings of the same level
     * (e.g. "Sociologie" then "et sciences sociales") becomes a single entry.
     */
    private fun collectHeadings(body: Element): List<Heading> {
        val headings = mutableListOf<Heading>()
        var previous: Element? = null
        for (heading in body.select("h1, h2, h3")) {
            val text = heading.text().trim()
            if (text.isEmpty()) continue
            val continuesPrevious = previous != null &&
                heading.previousElementSibling() === previous &&
                heading.tagName() == previous.tagName()
            if (continuesPrevious) {
                val last = headings.removeLast()
                headings += Heading(last.id, "${last.text} $text")
            } else {
                if (heading.id().isEmpty()) heading.attr("id", "heading-${headings.size + 1}")
                headings += Heading(heading.id(), text)
            }
            previous = heading
        }
        return headings
    }

    /** The most used language of the text runs, as a BCP 47 tag; "und" when unknown. */
    private fun dominantLanguage(word: HWPFDocument): String {
        val range = word.range
        val charactersByLanguage = mutableMapOf<Int, Int>()
        for (i in 0 until range.numCharacterRuns()) {
            val run = range.getCharacterRun(i)
            charactersByLanguage.merge(run.languageCode, run.text().length, Int::plus)
        }
        val lcid = charactersByLanguage.maxByOrNull { it.value }?.key ?: return "und"
        return LocaleID.lookupByLcid(lcid)?.languageTag?.takeIf { it.isNotBlank() } ?: "und"
    }

    private fun contentDocument(title: String, language: String, html: Document): String {
        html.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)
        val markup = html.body().html()

        return xhtml(
            title,
            language,
            head = """<link rel="stylesheet" type="text/css" href="style.css"/>""",
            body = markup
        )
    }

    private fun navDocument(title: String, language: String, headings: List<Heading>): String {
        val entries = headings
            .ifEmpty { listOf(Heading("", title)) }
            .joinToString("\n") { heading ->
                val href = if (heading.id.isEmpty()) "content.xhtml" else "content.xhtml#${heading.id}"
                """      <li><a href="${escapeXml(href)}">${escapeXml(heading.text)}</a></li>"""
            }
        return xhtml(
            title,
            language,
            head = "",
            body = """
  <nav epub:type="toc" id="toc">
    <h1>${escapeXml(title)}</h1>
    <ol>
$entries
    </ol>
  </nav>
            """.trimIndent()
        )
    }

    private fun xhtml(title: String, language: String, head: String, body: String): String = """
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$language" lang="$language">
<head>
<meta charset="UTF-8"/>
<title>${escapeXml(title)}</title>
$head
</head>
<body>
$body
</body>
</html>
    """.trimIndent()

    private fun packageDocument(identifier: String, title: String, author: String?, language: String, images: List<Image>): String {
        val uuid = UUID.nameUUIDFromBytes(identifier.toByteArray())
        val modified = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val creator = author?.let { "\n    <dc:creator>${escapeXml(it)}</dc:creator>" }.orEmpty()
        val imageItems = images.mapIndexed { index, image ->
            """    <item id="image${index + 1}" href="${image.path}" media-type="${image.mediaType}"/>"""
        }.joinToString("") { "\n$it" }

        return """
<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id" xml:lang="$language">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="book-id">urn:uuid:$uuid</dc:identifier>
    <dc:title>${escapeXml(title)}</dc:title>$creator
    <dc:language>$language</dc:language>
    <meta property="dcterms:modified">$modified</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="style" href="style.css" media-type="text/css"/>
    <item id="content" href="content.xhtml" media-type="application/xhtml+xml"/>$imageItems
  </manifest>
  <spine>
    <itemref idref="content"/>
  </spine>
</package>
        """.trimIndent()
    }

    private fun zipEpub(textFiles: Map<String, String>, images: List<Image>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            // The mimetype entry must come first and be stored uncompressed.
            val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetype.size.toLong()
                    crc = CRC32().apply { update(mimetype) }.value
                }
            )
            zip.write(mimetype)
            zip.closeEntry()

            textFiles.forEach { (path, content) -> zip.putEntry(path, content.toByteArray(Charsets.UTF_8)) }
            images.forEach { image -> zip.putEntry("OEBPS/${image.path}", image.bytes) }
        }
        return output.toByteArray()
    }

    private fun ZipOutputStream.putEntry(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /**
     * POI renders every paragraph as `<p>`. This turns heading paragraphs into `<h1>`-`<h3>` so that
     * e-readers get a table of contents: either the paragraph has a Word outline level, or its style
     * name looks like a heading (UQAC documents use custom styles such as "Titre niveau 1" or "Niveau 1.0").
     */
    private class HeadingAwareHtmlConverter(dom: org.w3c.dom.Document) : WordToHtmlConverter(dom) {
        override fun processParagraph(
            wordDocument: HWPFDocumentCore,
            parentElement: org.w3c.dom.Element,
            currentTableLevel: Int,
            paragraph: Paragraph,
            bulletText: String?
        ) {
            val previous = parentElement.lastChild
            super.processParagraph(wordDocument, parentElement, currentTableLevel, paragraph, bulletText)
            val added = parentElement.lastChild
            if (currentTableLevel < 1 && added !== previous && added is org.w3c.dom.Element && added.tagName == "p") {
                headingLevel(wordDocument, paragraph)?.let { level -> document.renameNode(added, null, "h$level") }
            }
        }

        private fun headingLevel(wordDocument: HWPFDocumentCore, paragraph: Paragraph): Int? {
            val style = wordDocument.styleSheet?.getStyleDescription(paragraph.styleIndex.toInt())?.name
            return DocToEpubConverter.headingLevel(style, paragraph.lvl)
        }
    }

    internal companion object {
        /**
         * Heading level (1-3) of a Word paragraph, or null for body text. [outlineLevel] is Word's
         * outline level (0-8, 9 = body text); when absent, the style name decides.
         */
        fun headingLevel(styleName: String?, outlineLevel: Int): Int? {
            if (outlineLevel in 0..8) return (outlineLevel + 1).coerceAtMost(3)
            val style = styleName?.trim() ?: return null
            if (HEADING_STYLE_PREFIXES.none { style.startsWith(it, ignoreCase = true) }) return null
            return style.firstOrNull { it.isDigit() }?.digitToInt()?.coerceIn(1, 3) ?: 1
        }

        private val HEADING_STYLE_PREFIXES = listOf("heading", "titre", "title", "niveau")

        private val EPUB_IMAGE_TYPES = setOf("image/gif", "image/jpeg", "image/png")

        private val CONTAINER_XML = """
<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
        """.trimIndent()
    }
}

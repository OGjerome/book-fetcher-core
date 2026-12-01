package com.joger.bookfetcher.provider

import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.testutil.FakeHttp
import com.joger.bookfetcher.testutil.hostAndPath
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UqacClassiquesProviderTest {

    private val crossrefJson = """
        {
          "message": {
            "items": [
              {
                "DOI": "10.1522/cla.due.reg",
                "title": ["Les règles de la méthode sociologique"],
                "author": [{ "given": "Émile", "family": "Durkheim" }],
                "resource": { "primary": { "URL": "https://classiques.uqam.ca/classiques/Durkheim_emile/regles/regles.html" } }
              },
              {
                "DOI": "10.1522/no.files",
                "resource": { "primary": { "URL": "https://classiques.uqam.ca/classiques/nofiles.html" } }
              },
              {
                "DOI": "10.1522/broken.page",
                "resource": { "primary": { "URL": "https://revues.uqac.ca/broken.html" } }
              },
              { "DOI": "10.1522/no.resource", "title": ["No landing page"] }
            ]
          }
        }
    """.trimIndent()

    private val landingPage = """
        <html><body>
          <a href="regles.doc">Word</a>
          <a href="regles.pdf">PDF</a>
          <a href="./regles.pdf">PDF again</a>
          <a href="https://classiques.uqam.ca/files/regles.RTF">RTF</a>
          <a href="/classiques/index.html">Back to index</a>
        </body></html>
    """.trimIndent()

    private fun fake() = FakeHttp().apply {
        on(hostAndPath("api.crossref.org", "/works"), crossrefJson)
        on(hostAndPath("classiques.uqam.ca", "/classiques/Durkheim_emile/regles/regles.html"), landingPage, contentType = "text/html")
        on(
            hostAndPath("classiques.uqam.ca", "/classiques/nofiles.html"),
            "<html><a href='other.html'>x</a></html>",
            contentType = "text/html"
        )
        on(hostAndPath("revues.uqac.ca", "/broken.html"), "error", code = 500, contentType = "text/html")
    }

    @Test
    fun `keeps only works whose landing page links to downloadable files`() = runBlocking {
        val books = UqacClassiquesProvider(fake().client).search(BookQuery(author = "durkheim"))

        val book = books.single()
        assertEquals("10.1522/cla.due.reg", book.id)
        assertEquals("Les règles de la méthode sociologique", book.title)
        assertEquals("Émile Durkheim", book.author)
        assertEquals("fr", book.language)
        assertEquals("uqac", book.sourceId)

        val base = "https://classiques.uqam.ca/classiques/Durkheim_emile/regles/"
        assertEquals(
            listOf(
                BookFormat.DOC to "${base}regles.doc",
                BookFormat.PDF to "${base}regles.pdf",
                BookFormat.RTF to "https://classiques.uqam.ca/files/regles.RTF",
                BookFormat.EPUB to "${base}regles.doc"
            ),
            book.downloadables.map { it.format to it.downloadUrl }
        )
        assertEquals("regles.pdf", book.downloadables[1].fileName)
    }

    @Test
    fun `offers Word 97-2003 files as EPUB converted on download`() = runBlocking {
        val book = UqacClassiquesProvider(fake().client).search(BookQuery(author = "durkheim")).single()

        val epub = book.downloadables.single { it.format == BookFormat.EPUB }
        assertEquals(BookFormat.DOC, epub.convertedFrom)
        assertEquals("regles.epub", epub.fileName)
        assertTrue(book.downloadables.filter { it.format != BookFormat.EPUB }.all { it.convertedFrom == null })
    }

    @Test
    fun `queries Crossref restricted to the UQAC DOI prefix`() = runBlocking {
        val http = fake()
        UqacClassiquesProvider(http.client).search(BookQuery(query = "durkheim", limit = 100))

        val crossrefUrl = http.requests.first().url
        assertEquals("durkheim", crossrefUrl.queryParameter("query"))
        assertEquals("prefix:10.1522", crossrefUrl.queryParameter("filter"))
        assertEquals("15", crossrefUrl.queryParameter("rows"))
    }

    @Test
    fun `returns no books when Crossref fails`() = runBlocking {
        val http = FakeHttp().apply { on(hostAndPath("api.crossref.org", "/works"), "", code = 500) }

        assertTrue(UqacClassiquesProvider(http.client).search(BookQuery(query = "durkheim")).isEmpty())
    }
}

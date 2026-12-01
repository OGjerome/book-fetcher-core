package com.joger.bookfetcher.provider

import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.testutil.FakeHttp
import com.joger.bookfetcher.testutil.hostAndPath
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpenLibraryProviderTest {

    private val searchJson = """
        {
          "docs": [
            { "key": "/works/OL1W", "title": "Candide", "author_name": ["Voltaire"], "ebook_access": "public", "ia": ["noEpub", "withEpub"] },
            { "key": "/works/OL2W", "title": "Borrow only", "author_name": ["Someone"], "ebook_access": "borrowable", "ia": ["borrowed"] },
            { "key": "/works/OL3W", "title": "No IA ids", "ebook_access": "public" },
            { "key": "/works/OL4W", "ebook_access": "public", "ia": ["untitled"] }
          ]
        }
    """.trimIndent()

    private fun fakeWithMetadata() = FakeHttp().apply {
        on(hostAndPath("openlibrary.org", "/search.json"), searchJson)
        on(hostAndPath("archive.org", "/metadata/noEpub/files"), """{"result":[{"name":"scan.pdf","format":"Text PDF"}]}""")
        on(hostAndPath("archive.org", "/metadata/withEpub/files"), """{"result":[{"name":"candide.epub","format":"EPUB"}]}""")
        on(hostAndPath("archive.org", "/metadata/untitled/files"), """{"result":[{"name":"x_file.EPUB"}]}""")
    }

    @Test
    fun `maps public domain works with an EPUB to books`() = runBlocking {
        val http = fakeWithMetadata()
        val books = OpenLibraryProvider(http.client).search(BookQuery(query = "candide", language = "fre"))

        assertEquals(listOf("OL1W", "OL4W"), books.map { it.id })

        val candide = books[0]
        assertEquals("Candide", candide.title)
        assertEquals("Voltaire", candide.author)
        assertEquals("fre", candide.language)
        assertEquals("openlibrary", candide.sourceId)
        assertEquals("https://openlibrary.org/works/OL1W", candide.pageUrl)
        val download = candide.downloadables.single()
        assertEquals(BookFormat.EPUB, download.format)
        assertEquals("https://archive.org/download/withEpub/candide.epub", download.downloadUrl)
        assertEquals("withEpub.epub", download.fileName)

        assertEquals("Unknown title", books[1].title)
        assertTrue(http.requests.none { it.url.encodedPath.contains("borrowed") }, "non-public works must not be resolved")
    }

    @Test
    fun `sends the query, clamped limit and language to Open Library`() = runBlocking {
        val http = fakeWithMetadata()
        OpenLibraryProvider(http.client).search(BookQuery(title = "candide", author = "voltaire", language = "fre", limit = 500))

        val searchUrl = http.requests.first().url
        assertEquals("candide voltaire", searchUrl.queryParameter("q"))
        assertEquals("20", searchUrl.queryParameter("limit"))
        assertEquals("fre", searchUrl.queryParameter("language"))
    }

    @Test
    fun `returns no books when the search fails`() = runBlocking {
        val http = FakeHttp().apply { on(hostAndPath("openlibrary.org", "/search.json"), "oops", code = 503) }

        assertTrue(OpenLibraryProvider(http.client).search(BookQuery(query = "candide")).isEmpty())
    }

    @Test
    fun `does not call the network for a blank query`() = runBlocking {
        val http = FakeHttp()

        assertTrue(OpenLibraryProvider(http.client).search(BookQuery(query = "  ")).isEmpty())
        assertTrue(http.requests.isEmpty())
    }
}

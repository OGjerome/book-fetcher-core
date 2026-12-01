package com.joger.bookfetcher.service

import com.joger.bookfetcher.model.Book
import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.provider.BookSourceProvider
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeProvider(
    override val id: String,
    override val downloadDomains: Set<String> = emptySet(),
    private val result: () -> List<Book> = { listOf(book(id)) }
) : BookSourceProvider {
    override val name: String = "Fake $id"
    override val description: String = "Fake provider"
    override val supportedFormats: List<BookFormat> = listOf(BookFormat.EPUB)
    val queries = mutableListOf<BookQuery>()

    override suspend fun search(query: BookQuery): List<Book> {
        queries += query
        return result()
    }

    companion object {
        fun book(sourceId: String) = Book(id = "$sourceId-1", title = "Title", sourceId = sourceId, sourceName = sourceId)
    }
}

class BookServiceTest {

    @Test
    fun `searches every provider and merges the results`() = runBlocking {
        val service = BookService(listOf(FakeProvider("a"), FakeProvider("b")))

        val response = service.search(BookQuery(query = "x", title = "y"))

        assertEquals(2, response.total)
        assertEquals("x y", response.query)
        assertEquals(setOf("a", "b"), response.books.map { it.sourceId }.toSet())
    }

    @Test
    fun `restricts the search to the requested source, case-insensitively`() = runBlocking {
        val a = FakeProvider("a")
        val b = FakeProvider("b")

        val response = BookService(listOf(a, b)).search(BookQuery(query = "x", source = "B"))

        assertEquals(listOf("b"), response.books.map { it.sourceId })
        assertTrue(a.queries.isEmpty())
    }

    @Test
    fun `returns an empty result for an unknown source`() = runBlocking {
        val response = BookService(listOf(FakeProvider("a"))).search(BookQuery(query = "x", source = "nope"))

        assertEquals(0, response.total)
    }

    @Test
    fun `a failing provider does not break the others`() = runBlocking {
        val failing = FakeProvider("broken") { throw IllegalStateException("boom") }

        val response = BookService(listOf(failing, FakeProvider("ok"))).search(BookQuery(query = "x"))

        assertEquals(listOf("ok"), response.books.map { it.sourceId })
    }

    @Test
    fun `allows downloads only from the providers' domains and their subdomains`() {
        val service = BookService(listOf(FakeProvider("a", setOf("archive.org")), FakeProvider("b", setOf("UQAM.ca"))))

        assertTrue(service.isAllowedDownloadUrl("https://archive.org/download/x/y.epub".toHttpUrl()))
        assertTrue(service.isAllowedDownloadUrl("https://ia800.us.archive.org/1/items/x/y.epub".toHttpUrl()))
        assertTrue(service.isAllowedDownloadUrl("http://classiques.uqam.ca/a.pdf".toHttpUrl()))

        assertFalse(service.isAllowedDownloadUrl("https://evilarchive.org/x".toHttpUrl()))
        assertFalse(service.isAllowedDownloadUrl("https://archive.org.evil.com/x".toHttpUrl()))
        assertFalse(service.isAllowedDownloadUrl("http://127.0.0.1:8080/api/health".toHttpUrl()))
        assertFalse(service.isAllowedDownloadUrl("http://169.254.169.254/latest/meta-data".toHttpUrl()))
    }
}

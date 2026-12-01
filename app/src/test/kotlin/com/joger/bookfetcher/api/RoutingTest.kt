package com.joger.bookfetcher.api

import com.joger.bookfetcher.module
import com.joger.bookfetcher.service.BookService
import com.joger.bookfetcher.service.FakeProvider
import com.joger.bookfetcher.testutil.FakeHttp
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class RoutingTest {

    private val http = FakeHttp()
    private val bookService = BookService(listOf(FakeProvider("fake", downloadDomains = setOf("archive.org"))))

    private fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(bookService, http.client) }
        block()
    }

    @Test
    fun `search without any query term is a bad request`() = withApp {
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/books/search?language=fr").status)
    }

    @Test
    fun `search returns the books of the providers`() = withApp {
        val response = client.get("/api/books/search?q=candide")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("\"fake-1\""))
    }

    @Test
    fun `download rejects missing or invalid urls`() = withApp {
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/books/download").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/books/download") { parameter("url", "file:///etc/passwd") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/books/download") { parameter("url", "not a url") }.status)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `download refuses hosts outside the sources' domains`() = withApp {
        for (url in listOf(
            "http://169.254.169.254/latest/meta-data",
            "https://archive.org.evil.com/x.epub",
            "http://localhost:8080/api/health"
        )) {
            val response = client.get("/api/books/download") { parameter("url", url) }
            assertEquals(HttpStatusCode.Forbidden, response.status, url)
        }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `download streams an allowed file with its length and a safe file name`() = withApp {
        val bytes = ByteArray(20_000) { (it % 251).toByte() }
        http.onBytes(
            { it.host == "ia800.us.archive.org" },
            bytes,
            contentType = "application/epub+zip",
            headers = mapOf("Content-Length" to bytes.size.toString())
        )

        val response = client.get("/api/books/download") {
            parameter("url", "https://ia800.us.archive.org/items/candide/candide.epub")
            parameter("fileName", "../evil\"\r\nX-Injected: 1.epub")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertArrayEquals(bytes, response.bodyAsBytes())
        assertEquals(ContentType.parse("application/epub+zip"), response.contentType())
        assertEquals(
            "attachment; filename=\"evil_X-Injected: 1.epub\"; filename*=UTF-8''evil%22X-Injected%3A%201.epub",
            response.headers[HttpHeaders.ContentDisposition]
        )
        assertEquals(null, response.headers["X-Injected"])
    }

    @Test
    fun `download defaults the file name to the last path segment`() = withApp {
        http.onBytes({ it.host == "archive.org" }, byteArrayOf(1, 2, 3))

        val response = client.get("/api/books/download") { parameter("url", "https://archive.org/download/x/Le%20livre.pdf?a=b") }

        assertEquals("attachment; filename=\"Le livre.pdf\"", response.headers[HttpHeaders.ContentDisposition])
    }

    @Test
    fun `download upstream errors become bad gateway`() = withApp {
        http.on({ it.host == "archive.org" }, "missing", code = 404)

        val response = client.get("/api/books/download") { parameter("url", "https://archive.org/download/x/y.epub") }

        assertEquals(HttpStatusCode.BadGateway, response.status)
    }

    private val sampleDoc = javaClass.getResourceAsStream("/fixtures/sample.doc")!!.readBytes()

    @Test
    fun `download converts a Word document to EPUB when EPUB is requested`() = withApp {
        http.onBytes({ it.encodedPath.endsWith(".doc") }, sampleDoc, contentType = "application/msword")

        val response = client.get("/api/books/download") {
            parameter("url", "https://archive.org/download/x/regles.doc")
            parameter("format", "epub")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.parse("application/epub+zip"), response.contentType())
        assertEquals("attachment; filename=\"regles.epub\"", response.headers[HttpHeaders.ContentDisposition])
        val firstEntry = ZipInputStream(ByteArrayInputStream(response.bodyAsBytes())).use { it.nextEntry?.name }
        assertEquals("mimetype", firstEntry)
    }

    @Test
    fun `download passes files through when no conversion is needed`() = withApp {
        http.onBytes({ it.encodedPath.endsWith(".doc") }, sampleDoc, contentType = "application/msword")
        http.onBytes({ it.encodedPath.endsWith(".epub") }, byteArrayOf(1, 2, 3), contentType = "application/epub+zip")

        val doc = client.get("/api/books/download") {
            parameter("url", "https://archive.org/download/x/regles.doc")
            parameter("format", "doc")
        }
        val epub = client.get("/api/books/download") {
            parameter("url", "https://archive.org/download/x/candide.epub")
            parameter("format", "EPUB")
        }

        assertArrayEquals(sampleDoc, doc.bodyAsBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), epub.bodyAsBytes())
    }

    @Test
    fun `download rejects an unknown format before calling upstream`() = withApp {
        val response = client.get("/api/books/download") {
            parameter("url", "https://archive.org/download/x/regles.doc")
            parameter("format", "mobi")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `download reports a failed conversion as bad gateway`() = withApp {
        // UQAC sometimes serves an HTML error page under a .doc URL.
        http.on({ it.encodedPath.endsWith(".doc") }, "<html>404 Not Found</html>", contentType = "text/html")

        val response = client.get("/api/books/download") {
            parameter("url", "https://archive.org/download/x/missing.doc")
            parameter("format", "epub")
        }

        assertEquals(HttpStatusCode.BadGateway, response.status)
    }
}

class AttachmentContentDispositionTest {

    @Test
    fun `keeps plain ASCII names as they are`() {
        assertEquals("attachment; filename=\"candide.epub\"", attachmentContentDisposition("candide.epub"))
    }

    @Test
    fun `adds an RFC 5987 name for non-ASCII characters`() {
        assertEquals(
            "attachment; filename=\"Les r_gles.pdf\"; filename*=UTF-8''Les%20r%C3%A8gles.pdf",
            attachmentContentDisposition("Les règles.pdf")
        )
    }

    @Test
    fun `strips paths and falls back to a default name`() {
        assertEquals("attachment; filename=\"book\"", attachmentContentDisposition("dir\\sub/  "))
        assertEquals("attachment; filename=\"a.pdf\"", attachmentContentDisposition("C:\\Windows\\a.pdf"))
    }
}

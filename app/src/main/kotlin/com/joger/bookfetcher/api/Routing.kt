package com.joger.bookfetcher.api

import com.joger.bookfetcher.conversion.ConversionException
import com.joger.bookfetcher.conversion.DocToEpubConverter
import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.service.BookService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URLEncoder

fun Application.configureRouting(
    bookService: BookService = BookService(),
    httpClient: OkHttpClient = OkHttpClient.Builder().followRedirects(true).build(),
    docToEpubConverter: DocToEpubConverter = DocToEpubConverter()
) {
    val logger = LoggerFactory.getLogger("BookFetcherRouting")

    // Network interceptors see every hop, so a redirect to a host outside the allowlist is refused too.
    val downloadClient = httpClient.newBuilder()
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!bookService.isAllowedDownloadUrl(url)) {
                throw IOException("Redirect to a disallowed host: ${url.host}")
            }
            chain.proceed(chain.request())
        }
        .build()

    routing {
        route("/api") {
            get("/health") {
                call.respond(mapOf("status" to "ok"))
            }

            get("/sources") {
                call.respond(bookService.getSources())
            }

            get("/books/search") {
                val queryParam = call.request.queryParameters["q"]
                val titleParam = call.request.queryParameters["title"]
                val authorParam = call.request.queryParameters["author"]
                val languageParam = call.request.queryParameters["language"]
                val sourceParam = call.request.queryParameters["source"]
                val limitParam = call.request.queryParameters["limit"]?.toIntOrNull() ?: 10

                val query = BookQuery(
                    query = queryParam,
                    title = titleParam,
                    author = authorParam,
                    language = languageParam,
                    source = sourceParam,
                    limit = limitParam
                )

                if (query.fullTextQuery.isBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "Please provide at least 'q', 'title' or 'author' query parameter.")
                    )
                    return@get
                }

                val results = bookService.search(query)
                call.respond(results)
            }

            get("/books/download") {
                val rawUrl = call.request.queryParameters["url"]
                if (rawUrl.isNullOrBlank()) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing 'url' query parameter."))
                    return@get
                }

                val targetUrl = rawUrl.toHttpUrlOrNull()
                if (targetUrl == null) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "Invalid 'url': only absolute http(s) URLs are accepted.")
                    )
                    return@get
                }

                if (!bookService.isAllowedDownloadUrl(targetUrl)) {
                    call.respond(
                        HttpStatusCode.Forbidden,
                        mapOf("error" to "Downloads are only allowed from the supported book sources.")
                    )
                    return@get
                }

                val formatParam = call.request.queryParameters["format"]
                val requestedFormat = formatParam?.let { value ->
                    BookFormat.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                }
                if (formatParam != null && requestedFormat == null) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf("error" to "Unknown 'format'. Expected one of: ${BookFormat.entries.joinToString()}.")
                    )
                    return@get
                }
                // Word 97-2003 files are converted when EPUB is asked for; any other format is passed through.
                val convertToEpub = requestedFormat == BookFormat.EPUB && targetUrl.encodedPath.lowercase().endsWith(".doc")

                val fileName = call.request.queryParameters["fileName"]
                    ?: targetUrl.pathSegments.lastOrNull().orEmpty()

                val request = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "BookFetcher/1.0 (Mozilla/5.0)")
                    .build()

                val response = try {
                    withContext(Dispatchers.IO) { downloadClient.newCall(request).execute() }
                } catch (e: IOException) {
                    logger.warn("Download failed for {}: {}", targetUrl, e.message)
                    call.respond(HttpStatusCode.BadGateway, mapOf("error" to "Upstream download failed."))
                    return@get
                }

                val body = response.body
                if (!response.isSuccessful || body == null) {
                    response.close()
                    call.respond(
                        HttpStatusCode.BadGateway,
                        mapOf("error" to "Upstream download failed with HTTP ${response.code}")
                    )
                    return@get
                }

                if (convertToEpub) {
                    val epub = try {
                        val doc = response.use { withContext(Dispatchers.IO) { readAtMost(body, MAX_CONVERTIBLE_BYTES) } }
                        withContext(Dispatchers.Default) {
                            docToEpubConverter.convert(doc, targetUrl.toString(), fallbackTitle = fileName.substringBeforeLast('.'))
                        }
                    } catch (e: ConversionException) {
                        logger.warn("EPUB conversion failed for {}: {}", targetUrl, e.message)
                        call.respond(HttpStatusCode.BadGateway, mapOf("error" to "Could not convert the document to EPUB."))
                        return@get
                    } catch (e: IOException) {
                        logger.warn("Download failed for {}: {}", targetUrl, e.message)
                        call.respond(HttpStatusCode.BadGateway, mapOf("error" to "Upstream download failed."))
                        return@get
                    }

                    val epubName = fileName.substringBeforeLast('.') + ".epub"
                    call.response.header(HttpHeaders.ContentDisposition, attachmentContentDisposition(epubName))
                    call.respondBytes(epub, EPUB_CONTENT_TYPE)
                    return@get
                }

                val contentType = body.contentType()
                    ?.toString()
                    ?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                    ?: ContentType.Application.OctetStream

                call.response.header(HttpHeaders.ContentDisposition, attachmentContentDisposition(fileName))

                call.respondBytesWriter(
                    contentType = contentType,
                    contentLength = body.contentLength().takeIf { it >= 0 }
                ) {
                    response.use {
                        withContext(Dispatchers.IO) {
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                var bytesRead: Int
                                while (input.read(buffer).also { bytesRead = it } != -1) {
                                    writeFully(buffer, 0, bytesRead)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Upper bound for a document downloaded into memory to be converted. */
private const val MAX_CONVERTIBLE_BYTES = 50 * 1024 * 1024

private val EPUB_CONTENT_TYPE = ContentType("application", "epub+zip")

private fun readAtMost(body: ResponseBody, maxBytes: Int): ByteArray {
    if (body.contentLength() > maxBytes) throw ConversionException("Document larger than $maxBytes bytes")
    val bytes = body.byteStream().use { it.readNBytes(maxBytes + 1) }
    if (bytes.size > maxBytes) throw ConversionException("Document larger than $maxBytes bytes")
    return bytes
}

/**
 * Builds a safe `Content-Disposition: attachment` value: path components and control characters are
 * stripped, an ASCII fallback goes in `filename`, and the original name in RFC 5987 `filename*` when needed.
 */
internal fun attachmentContentDisposition(requestedName: String): String {
    val name = requestedName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot { it.isISOControl() }
        .trim()
        .take(200)
        .ifBlank { "book" }

    val asciiName = name.map { c -> if (c.code in 0x20..0x7E && c != '"' && c != '\\') c else '_' }.joinToString("")
    if (asciiName == name) return "attachment; filename=\"$asciiName\""

    val encoded = URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20").replace("*", "%2A")
    return "attachment; filename=\"$asciiName\"; filename*=UTF-8''$encoded"
}

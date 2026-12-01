package com.joger.bookfetcher.provider

import com.joger.bookfetcher.model.Book
import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.model.Downloadable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.slf4j.LoggerFactory

class UqacClassiquesProvider(
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(true).build()
) : BookSourceProvider {

    private val logger = LoggerFactory.getLogger(UqacClassiquesProvider::class.java)
    private val jsonParser = Json { ignoreUnknownKeys = true }

    override val id: String = "uqac"
    override val name: String = "Les Classiques des sciences sociales (UQAC / UQAM)"
    override val description: String = "Free French-language digital library of humanities and social sciences texts"
    override val supportedFormats: List<BookFormat> = listOf(
        BookFormat.PDF,
        BookFormat.DOC,
        BookFormat.RTF,
        BookFormat.EPUB
    )
    override val downloadDomains: Set<String> = setOf("uqam.ca", "uqac.ca")

    override suspend fun search(query: BookQuery): List<Book> = withContext(Dispatchers.IO) {
        val q = query.fullTextQuery
        if (q.isBlank()) return@withContext emptyList()

        val url = "https://api.crossref.org/works".toHttpUrl().newBuilder()
            .addQueryParameter("query", q)
            .addQueryParameter("filter", "prefix:10.1522")
            .addQueryParameter("rows", query.limit.coerceIn(1, 15).toString())
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "BookFetcher/1.0 (mailto:contact@bookfetcher.local)")
            .build()

        val books = mutableListOf<Book>()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logger.warn("Crossref API failed with code: {}", response.code)
                    return@withContext emptyList()
                }

                val body = response.body?.string() ?: return@withContext emptyList()
                val root = jsonParser.parseToJsonElement(body).jsonObject
                val message = root["message"]?.jsonObject ?: return@withContext emptyList()
                val items = message["items"]?.jsonArray ?: return@withContext emptyList()

                for (itemElement in items) {
                    val item = itemElement.jsonObject
                    val doi = item["DOI"]?.jsonPrimitive?.content ?: ""
                    val title = item["title"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content ?: "Unknown title"

                    val author = item["author"]?.jsonArray?.firstOrNull()?.let { authorElement ->
                        val authorObj = authorElement.jsonObject
                        val given = authorObj["given"]?.jsonPrimitive?.content.orEmpty()
                        val family = authorObj["family"]?.jsonPrimitive?.content.orEmpty()
                        "$given $family".trim().takeIf { it.isNotBlank() }
                    }

                    val pageUrl = item["resource"]?.jsonObject
                        ?.get("primary")?.jsonObject
                        ?.get("URL")?.jsonPrimitive?.content

                    if (!pageUrl.isNullOrBlank()) {
                        val downloadables = extractDownloadLinks(pageUrl)
                        if (downloadables.isNotEmpty()) {
                            books.add(
                                Book(
                                    id = doi,
                                    title = title,
                                    author = author,
                                    language = "fr",
                                    sourceId = id,
                                    sourceName = name,
                                    pageUrl = pageUrl,
                                    downloadables = downloadables
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            logger.error("Error while searching Classiques UQAC via Crossref", e)
        }

        books
    }

    private fun extractDownloadLinks(pageUrl: String): List<Downloadable> = try {
        fetchPage(pageUrl)?.let { html -> parseDownloadLinks(html, pageUrl) } ?: emptyList()
    } catch (e: Exception) {
        logger.debug("Failed to extract links from page {}: {}", pageUrl, e.message)
        emptyList()
    }

    private fun fetchPage(pageUrl: String): String? {
        val request = Request.Builder()
            .url(pageUrl)
            .header("User-Agent", "Mozilla/5.0 (compatible; BookFetcher/1.0)")
            .build()

        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                logger.debug("Page {} returned HTTP {}", pageUrl, response.code)
                null
            } else {
                response.body?.string()
            }
        }
    }

    private fun parseDownloadLinks(html: String, pageUrl: String): List<Downloadable> {
        val doc = Jsoup.parse(html, pageUrl)
        val links = doc.select("a[href]")
        val results = mutableListOf<Downloadable>()

        for (link in links) {
            val absUrl = link.absUrl("href")
            val lower = absUrl.lowercase()
            val format = when {
                lower.endsWith(".epub") -> BookFormat.EPUB
                lower.endsWith(".pdf") -> BookFormat.PDF
                lower.endsWith(".doc") || lower.endsWith(".docx") -> BookFormat.DOC
                lower.endsWith(".rtf") -> BookFormat.RTF
                else -> null
            }

            if (format != null) {
                val fileName = absUrl.substringAfterLast('/')
                results.add(
                    Downloadable(
                        format = format,
                        downloadUrl = absUrl,
                        fileName = fileName
                    )
                )
            }
        }

        // Word 97-2003 files are also offered as EPUB, converted on download (see DocToEpubConverter).
        val converted = results
            .filter { it.format == BookFormat.DOC && it.downloadUrl.lowercase().endsWith(".doc") }
            .map {
                Downloadable(
                    format = BookFormat.EPUB,
                    downloadUrl = it.downloadUrl,
                    fileName = it.fileName?.substringBeforeLast('.')?.plus(".epub"),
                    convertedFrom = BookFormat.DOC
                )
            }

        return (results + converted).distinctBy { it.format to it.downloadUrl }
    }
}

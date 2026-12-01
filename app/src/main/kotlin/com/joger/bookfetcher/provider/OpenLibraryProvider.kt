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
import org.slf4j.LoggerFactory

class OpenLibraryProvider(
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(true).build()
) : BookSourceProvider {

    private val logger = LoggerFactory.getLogger(OpenLibraryProvider::class.java)
    private val jsonParser = Json { ignoreUnknownKeys = true }

    override val id: String = "openlibrary"
    override val name: String = "Open Library / Internet Archive"
    override val description: String = "Open Library catalogue linked to Internet Archive public domain ebooks"
    override val supportedFormats: List<BookFormat> = listOf(BookFormat.EPUB)
    override val downloadDomains: Set<String> = setOf("archive.org")

    override suspend fun search(query: BookQuery): List<Book> = withContext(Dispatchers.IO) {
        val q = query.fullTextQuery
        if (q.isBlank()) return@withContext emptyList()

        val urlBuilder = "https://openlibrary.org/search.json".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "title,author_name,ia,ebook_access,key")
            .addQueryParameter("limit", query.limit.coerceIn(1, 20).toString())

        query.language?.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter("language", it)
        }

        val request = Request.Builder().url(urlBuilder.build()).build()

        val candidates = mutableListOf<Candidate>()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logger.warn("Open Library search failed with status code: {}", response.code)
                    return@withContext emptyList()
                }

                val body = response.body?.string() ?: return@withContext emptyList()
                val root = jsonParser.parseToJsonElement(body).jsonObject
                val docs = root["docs"]?.jsonArray ?: return@withContext emptyList()

                for (docElement in docs) {
                    val doc = docElement.jsonObject
                    val ebookAccess = doc["ebook_access"]?.jsonPrimitive?.content
                    val iaArray = doc["ia"]?.jsonArray
                    val title = doc["title"]?.jsonPrimitive?.content ?: "Unknown title"
                    val author = doc["author_name"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
                    val key = doc["key"]?.jsonPrimitive?.content ?: ""

                    if (ebookAccess == "public" && iaArray != null && iaArray.isNotEmpty()) {
                        val iaIds = iaArray.map { it.jsonPrimitive.content }
                        candidates.add(Candidate(key, title, author, iaIds))
                    }
                }
            }
        } catch (e: Exception) {
            logger.error("Error while searching Open Library", e)
            return@withContext emptyList()
        }

        val books = mutableListOf<Book>()

        for (candidate in candidates) {
            val downloadables = mutableListOf<Downloadable>()

            for (iaId in candidate.iaIds.take(2)) {
                val epubFile = findIaEpubFile(iaId)
                if (epubFile != null) {
                    val downloadUrl = "https://archive.org/download/$iaId/$epubFile"
                    downloadables.add(
                        Downloadable(
                            format = BookFormat.EPUB,
                            downloadUrl = downloadUrl,
                            fileName = "$iaId.epub"
                        )
                    )
                    break
                }
            }

            if (downloadables.isNotEmpty()) {
                books.add(
                    Book(
                        id = candidate.key.removePrefix("/works/"),
                        title = candidate.title,
                        author = candidate.author,
                        language = query.language,
                        sourceId = id,
                        sourceName = name,
                        pageUrl = "https://openlibrary.org${candidate.key}",
                        downloadables = downloadables
                    )
                )
            }
        }

        books
    }

    private fun findIaEpubFile(iaId: String): String? {
        val metadataUrl = "https://archive.org/metadata/$iaId/files"
        val metadataRequest = Request.Builder().url(metadataUrl).build()

        return try {
            client.newCall(metadataRequest).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val root = jsonParser.parseToJsonElement(body).jsonObject
                val files = root["result"]?.jsonArray ?: return null

                for (fileElement in files) {
                    val fileObj = fileElement.jsonObject
                    val format = fileObj["format"]?.jsonPrimitive?.content
                    val name = fileObj["name"]?.jsonPrimitive?.content ?: continue

                    if ("EPUB".equals(format, ignoreCase = true) || name.endsWith(".epub", ignoreCase = true)) {
                        return name
                    }
                }
                null
            }
        } catch (e: Exception) {
            logger.debug("Failed to fetch IA metadata for {}: {}", iaId, e.message)
            null
        }
    }

    private data class Candidate(
        val key: String,
        val title: String,
        val author: String?,
        val iaIds: List<String>
    )
}

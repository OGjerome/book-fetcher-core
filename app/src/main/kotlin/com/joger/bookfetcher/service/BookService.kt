package com.joger.bookfetcher.service

import com.joger.bookfetcher.model.Book
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.model.SearchResponse
import com.joger.bookfetcher.model.SourceInfo
import com.joger.bookfetcher.provider.BookSourceProvider
import com.joger.bookfetcher.provider.OpenLibraryProvider
import com.joger.bookfetcher.provider.UqacClassiquesProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import org.slf4j.LoggerFactory

class BookService(
    providers: List<BookSourceProvider> = listOf(
        OpenLibraryProvider(),
        UqacClassiquesProvider()
    )
) {
    private val logger = LoggerFactory.getLogger(BookService::class.java)
    private val providerMap: Map<String, BookSourceProvider> = providers.associateBy { it.id }
    private val downloadDomains: Set<String> = providers.flatMap { it.downloadDomains }.map { it.lowercase() }.toSet()

    fun getSources(): List<SourceInfo> = providerMap.values.map { it.toSourceInfo() }

    /** True if [url] is served by one of the registered sources' download domains (or a subdomain of one). */
    fun isAllowedDownloadUrl(url: HttpUrl): Boolean {
        val host = url.host.lowercase()
        return downloadDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    suspend fun search(query: BookQuery): SearchResponse = coroutineScope {
        val targetProviders = if (!query.source.isNullOrBlank()) {
            val provider = providerMap[query.source.lowercase()]
            if (provider == null) {
                logger.warn("Source '${query.source}' not found. Available: {}", providerMap.keys)
                emptyList()
            } else {
                listOf(provider)
            }
        } else {
            providerMap.values.toList()
        }

        // Search concurrently across providers
        val deferredResults = targetProviders.map { provider ->
            async {
                try {
                    provider.search(query)
                } catch (e: Exception) {
                    logger.error("Provider ${provider.id} failed to execute query: ${query.fullTextQuery}", e)
                    emptyList<Book>()
                }
            }
        }

        val allBooks = deferredResults.awaitAll().flatten()

        SearchResponse(
            total = allBooks.size,
            query = query.fullTextQuery,
            books = allBooks
        )
    }
}

package com.joger.bookfetcher.provider

import com.joger.bookfetcher.model.Book
import com.joger.bookfetcher.model.BookFormat
import com.joger.bookfetcher.model.BookQuery
import com.joger.bookfetcher.model.SourceInfo

interface BookSourceProvider {
    val id: String
    val name: String
    val description: String
    val supportedFormats: List<BookFormat>

    /**
     * Domains (subdomains included) that this source's download links are served from.
     * The download proxy refuses any URL outside the union of these domains.
     */
    val downloadDomains: Set<String>

    suspend fun search(query: BookQuery): List<Book>

    fun toSourceInfo(): SourceInfo = SourceInfo(
        id = id,
        name = name,
        description = description,
        supportedFormats = supportedFormats
    )
}

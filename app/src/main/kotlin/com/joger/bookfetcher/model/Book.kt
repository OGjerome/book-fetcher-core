package com.joger.bookfetcher.model

import kotlinx.serialization.Serializable

@Serializable
enum class BookFormat {
    EPUB,
    PDF,
    DOC,
    RTF,
    TXT,
    OTHER
}

@Serializable
data class Downloadable(
    val format: BookFormat,
    val downloadUrl: String,
    val fileName: String? = null,
    val fileSizeApprox: String? = null
)

@Serializable
data class Book(
    val id: String,
    val title: String,
    val author: String? = null,
    val language: String? = null,
    val sourceId: String,
    val sourceName: String,
    val pageUrl: String? = null,
    val downloadables: List<Downloadable> = emptyList()
)

data class BookQuery(
    val query: String? = null,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
    val source: String? = null,
    val limit: Int = 10
) {
    val fullTextQuery: String
        get() = listOfNotNull(
            query?.takeIf { it.isNotBlank() },
            title?.takeIf { it.isNotBlank() },
            author?.takeIf { it.isNotBlank() }
        ).joinToString(" ").trim()
}

@Serializable
data class SearchResponse(
    val total: Int,
    val query: String,
    val books: List<Book>
)

@Serializable
data class SourceInfo(
    val id: String,
    val name: String,
    val description: String,
    val supportedFormats: List<BookFormat>
)

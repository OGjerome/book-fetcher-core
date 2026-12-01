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

/**
 * A file that can be fetched through `/api/books/download?url={downloadUrl}&format={format}`.
 * When [convertedFrom] is set, [downloadUrl] points to a file in that format and the API converts it
 * to [format] on download (e.g. a Word .doc served as EPUB).
 */
@Serializable
data class Downloadable(
    val format: BookFormat,
    val downloadUrl: String,
    val fileName: String? = null,
    val fileSizeApprox: String? = null,
    val convertedFrom: BookFormat? = null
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

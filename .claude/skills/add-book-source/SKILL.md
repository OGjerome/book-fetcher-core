---
name: add-book-source
description: Add a new ebook source (provider) to the book-fetcher search API. Use when asked to support a new site, catalogue or API for finding/downloading books.
argument-hint: <source name or URL>
---

Add a new `BookSourceProvider` for: $ARGUMENTS

1. **Investigate the source first.** Find a JSON API (preferred) or a stable HTML structure. Note the search URL, how download links (EPUB/PDF/...) are exposed, rate limits, and any User-Agent or contact requirement. If no public-domain/legal download path exists, stop and tell the user.

2. **Create `app/src/main/kotlin/com/joger/bookfetcher/provider/<Name>Provider.kt`** following `OpenLibraryProvider.kt`:
   - Constructor default arg `client: OkHttpClient = OkHttpClient.Builder().followRedirects(true).build()` (injectable for tests).
   - Unique lowercase `id` (it is the `source` query param value), English `name`/`description`, accurate `supportedFormats`.
   - Declare `downloadDomains` (where the files are hosted, subdomains included), otherwise the download proxy returns 403.
   - `search()` body inside `withContext(Dispatchers.IO)` (OkHttp is blocking). Return `emptyList()` when `query.fullTextQuery` is blank.
   - Clamp `query.limit` to a sane max for the upstream; honour `query.language` if the upstream supports it.
   - Build URLs with `HttpUrl.newBuilder().addQueryParameter(...)`, never string concatenation.
   - Non-2xx → log a warning and return `emptyList()`. Don't let one bad result throw away the whole list.
   - Fill `Book.sourceId`/`sourceName` from the provider, set `pageUrl`, and only return books that have at least one `Downloadable`.
   - Parse JSON with `Json { ignoreUnknownKeys = true }`; scrape HTML with jsoup (set a timeout).
   - Watch for N+1 calls per result; cap them (OpenLibrary checks at most 2 IA ids per book).

3. **Register it** in the default `providers` list of `BookService` (`service/BookService.kt`).

4. **Test it** in `app/src/test/kotlin/com/joger/bookfetcher/` without hitting the real network: inject `FakeHttp().client` (`app/src/test/kotlin/com/joger/bookfetcher/testutil/FakeHttp.kt`) with canned responses, and assert the mapping to `Book`/`Downloadable`. Update `AppTest.testSourcesEndpoint` to expect the new id.

5. **Verify**: run `/verify` (or at least `./gradlew test`), then try a real search with `source=<id>`.

6. Update the README's list of sources (in English).

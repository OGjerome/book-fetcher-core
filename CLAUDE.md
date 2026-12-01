# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Ktor (Netty) REST API that searches several public-domain ebook sources and proxies downloads. Single Gradle module `app`, Kotlin on a Java 21 toolchain. A web frontend is planned (CORS already allows ports 3000/5173), so treat changes to the `/api` JSON shape as breaking.

## Commands

- Run: `./gradlew run`. Port/host come from the `PORT` (default 8080) and `HOST` (default `0.0.0.0`) env vars, e.g. `PORT=3001 ./gradlew run`.
- Single test class: `./gradlew test --tests "com.joger.bookfetcher.AppTest"`
- Lint/format: `./gradlew ktlintCheck` / `./gradlew ktlintFormat`. Style rules live in `.editorconfig` (`intellij_idea` style, no trailing commas). A hook in `.claude/settings.json` runs the `ktlint` CLI on every `.kt`/`.kts` file Claude edits. The CLI version must match `ktlint-tool` in `libs.versions.toml`.

## Architecture notes

- Search goes through `BookService` in `service/`. It runs every `BookSourceProvider` in parallel and swallows each provider's failure, logging it and returning an empty list. An unknown `source` returns an empty result, not an error.
- To add a source, implement `BookSourceProvider` and register it in the default `providers` list in `BookService`. The `/add-book-source` skill covers this.
- `BookQuery.fullTextQuery` joins `q`, `title` and `author` into one string. The providers never apply `title` or `author` as separate filters.
- `UqacClassiquesProvider` does not call a UQAC API. It queries Crossref (DOI prefix `10.1522`) and scrapes each landing page with jsoup.
- Outgoing HTTP uses **OkHttp**, which is blocking. Wrap calls in `withContext(Dispatchers.IO)`. The Ktor client is only used in tests.
- Dependencies are injected through constructor or function default arguments, as in `BookService(providers = ...)` and `configureRouting(bookService, httpClient)`. There is no DI framework, so keep this pattern and use it to inject fakes in tests.
- kotlinx-coroutines is not declared in `libs.versions.toml` and comes in only through Ktor. Declare it explicitly before relying on new coroutine APIs.
- Configuration lives in code. `src/main/resources` holds only `logback.xml`; there is no `application.conf`.

## Gotchas

- `GET /api/books/download` only proxies URLs whose host is in some provider's `downloadDomains` or a subdomain of one. A network interceptor checks this again on every redirect. A new provider must declare where its files are hosted, or its downloads get a 403. Build the `Content-Disposition` header only through `attachmentContentDisposition()`.
- DOC→EPUB conversion (`conversion/DocToEpubConverter`) uses POI's `WordToHtmlConverter`, then rebuilds an EPUB 3 by hand. UQAC documents mark their headings with custom style names such as "Niveau 1.0" or "Titre niveau 1", not Word outline levels, so heading detection relies on style names. Check any change with the epubcheck test in `DocToEpubConverterTest`. Outside tables, POI passes `Integer.MIN_VALUE` as the table level.
- Tests never touch the network. Inject `testutil.FakeHttp().client` into providers, pass `module(bookService, httpClient)` in route tests, and use `FakeProvider` for the service. An unexpected HTTP request in a test fails it.

## Conventions

- Write everything in English: code, comments, logs, API errors, user-facing fallback strings and the README. Proper names of sources (e.g. "Les Classiques des sciences sociales") stay as is.
- Use explicit single-name imports, not wildcards.
- Branching: work on `dev`, and open PRs from `dev` to `main`.

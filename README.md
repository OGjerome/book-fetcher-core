# Book Fetcher API

A Kotlin REST API (built with Ktor) for searching and downloading public-domain books from several sources (Open Library / Internet Archive, Les Classiques des sciences sociales from UQAC/UQAM, and more).

## Running the server

```bash
./gradlew run
```

By default the API listens on `http://localhost:8080`.
You can set the port (and host) with environment variables:
```bash
PORT=3001 ./gradlew run
```

## API endpoints

### 1. Health check
* **GET** `/api/health`
* Response: `{"status": "ok"}`

### 2. List the supported sources
* **GET** `/api/sources`
* Response:
```json
[
  {
    "id": "openlibrary",
    "name": "Open Library / Internet Archive",
    "description": "Open Library catalogue linked to Internet Archive public domain ebooks",
    "supportedFormats": ["EPUB"]
  },
  {
    "id": "uqac",
    "name": "Les Classiques des sciences sociales (UQAC / UQAM)",
    "description": "Free French-language digital library of humanities and social sciences texts",
    "supportedFormats": ["PDF", "DOC", "RTF", "EPUB"]
  }
]
```

### 3. Search for books
* **GET** `/api/books/search?q=...&source=...&limit=...`
  * Query parameters (at least one of `q`, `title` or `author` is required):
    * `q`: full-text search (title / author).
    * `title`: book title.
    * `author`: author name.
    * `language`: language code (e.g. `fr`, `en`).
    * `source`: restrict to one source (`openlibrary` or `uqac`). By default all sources are searched in parallel.
    * `limit`: number of results per source (default: 10).

  `title` and `author` are added to the full-text query; sources do not filter on them separately.

Example:
```bash
curl "http://localhost:8080/api/books/search?q=durkheim&source=uqac"
```

### 4. Download a book (streaming proxy)
* **GET** `/api/books/download?url={targetDownloadUrl}&fileName={customFileName}`
* Streams the file with the appropriate headers (`Content-Disposition: attachment; filename=...`), which avoids CORS issues between your front-end and third-party hosts.
* Only URLs served by a supported source are accepted (currently `archive.org`, `uqam.ca`, `uqac.ca` and their subdomains), including after redirects. Other hosts get `403`, malformed URLs `400`, and upstream failures `502`.

## Development

```bash
./gradlew test          # tests (no network access: HTTP calls are faked)
./gradlew ktlintCheck   # lint
./gradlew ktlintFormat  # auto-format
```

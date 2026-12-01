---
name: verify
description: Verify changes to the book-fetcher API end to end — run the test suite, boot the server, and hit the real endpoints. Use after changing routing, providers, models or the service, before reporting work as done.
---

Run from the repo root and report each step's actual result.

1. `./gradlew test` — if it fails, show the failing test output and stop.

2. Start the server on a free port in the background (avoid 8080 in case something else uses it):
   `PORT=18080 ./gradlew run` (run_in_background). Wait until `curl -sf http://localhost:18080/api/health` succeeds (poll for up to ~60s; first run compiles).

3. Smoke-test:
   - `curl -s http://localhost:18080/api/health` → `{"status":"ok"}`
   - `curl -s http://localhost:18080/api/sources` → lists every registered provider id
   - `curl -s 'http://localhost:18080/api/books/search?q=<term>&limit=3'` → `total`, `books[]` with `downloadables`. Use a term relevant to the change (default `q=voltaire`); also try `&source=<id>` for any provider you touched.
   - `curl -s -o /dev/null -w '%{http_code}' 'http://localhost:18080/api/books/search'` → `400`
   - If the download route changed: take a `downloadUrl` from the search result and `curl -sI 'http://localhost:18080/api/books/download?url=<encoded>&fileName=test.epub'` → 200 with `Content-Disposition`.

4. Stop the server (kill the background task / process on port 18080) — never leave it running.

5. Summarize: tests pass/fail, each endpoint's status, and anything surprising (empty results from a provider, slow searches, errors in server logs). Network-dependent empty results are worth flagging but are not necessarily a code bug.

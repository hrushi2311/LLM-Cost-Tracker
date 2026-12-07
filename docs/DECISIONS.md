# Decisions

Choices made where SPEC.md was ambiguous or had to be adapted. Newest last.

## Milestone 1 – Skeleton

- **Spring Boot 3.5.16, Gradle 9.9.2.** "Spring Boot 3 (latest stable)" read as the newest 3.x release on Maven Central at build time (2026-11-24); Gradle is the current release.
- **Java 21 bytecode via `options.release = 21`, no toolchain.** A Gradle toolchain would require a local JDK 21 or an auto-provisioning plugin (an unlisted dependency). Compiling with `--release 21` on any JDK 21+ produces Java 21 bytecode and API checks; CI and the Docker build both use JDK 21.
- **No frontend stage in the Dockerfile yet.** `frontend/` does not exist until milestone 6, and `npm ci` fails without a `package.json`. The node stage from the spec is added with the frontend.
- **`bootJar` named `llm-cost-tracker.jar`, plain `jar` disabled,** so the Dockerfile copies one known file instead of a glob.
- **Readiness includes the database.** `/actuator/health/readiness` reports DOWN when Postgres is unreachable; liveness does not depend on it. Health details are hidden (`show-details: never`), since the endpoint is public.
- **Admin password validated at startup** with Bean Validation on `TrackerProperties` (empty or < 12 characters → startup fails). Added in milestone 1 because the compose file already requires the variable.
- **CI runs the compose stack.** Besides `./gradlew test`, the CI `docker` job builds the image, runs `docker compose up`, waits for the container healthcheck and counts the seven tables — the milestone 1 acceptance check, automated.
- **Healthcheck uses `wget`.** Checked on 2026-11-24: `eclipse-temurin:21-jre` (Ubuntu 26.04) ships `/usr/bin/wget` (but not `curl`), so the spec's healthcheck works without extra packages.
- **JVM default time zone pinned to UTC** in `main()` and in the test JVM. The spec stores all timestamps in UTC; also, pgjdbc sends the JVM zone on connect and Postgres 16 rejects legacy aliases such as `Asia/Calcutta`, which broke startup on such hosts. Budget periods will use `TRACKER_TIMEZONE` explicitly.
- **Compose image is `llm-cost-tracker:latest` for now.** The spec's `ghcr.io/OWNER/...` placeholder is rejected by Docker (repository names must be lowercase). Milestone 9 switches it to the real GHCR path once the owner and project name are settled.
- **Dependabot ignores major bumps of Spring Boot and `eclipse-temurin`.** The spec pins Spring Boot 3 and Java 21; Dependabot opened 3.5→4.2 and 21→25 PRs on the first run. Minor and patch updates still flow.
- **`.env` also passed to the app via `env_file` (optional)** so any `TRACKER_*` variable added to `.env` reaches the app without editing the compose file.

## Milestone 2 – OpenAI non-streaming proxy

- **OpenAI usage fields verified on 2026-11-24** against the API reference (developers.openai.com, Chat object). `prompt_tokens`, `completion_tokens`, `prompt_tokens_details.cached_tokens` and `completion_tokens_details.reasoning_tokens` match the spec. The reference also lists `prompt_tokens_details.cache_write_tokens`, which the spec says OpenAI does not have; it is **not recorded** in v0.1 (the docs do not say whether it is billed separately or included in `prompt_tokens`). Revisit when OpenAI documents its billing.
- **Fixtures are real-shaped, not captured.** `fixtures/openai/*.json` follow the documented `ChatCompletion` schema with made-up IDs and counts. They are pretty-printed on purpose, so the byte-identity test would catch any re-serialisation.
- **The SDK test also sets `X-Tracker-Key`.** With `TRACKER_REQUIRE_PROJECT_KEY=true` (the default) the project key header is needed. SDKs set it as a default header in client config (`putHeader`, `default_headers`), so the calls themselves are unchanged.
- **Without a key and with `TRACKER_REQUIRE_PROJECT_KEY=false`, calls are forwarded but not recorded,** because every `usage_event` needs a project. The simplest option; revisit if users want a default project.
- **`Accept-Encoding` is removed only on recorded calls,** so the upstream answers uncompressed and the side copy can be parsed. The client still receives exactly the bytes the upstream sent. Other paths keep the client's `Accept-Encoding`.
- **Streaming requests (`"stream": true`) and `text/event-stream` responses are relayed but not recorded** until milestone 5.
- **Project keys are cached in memory,** refreshed every 30 s and on each cache-miss lookup, so known keys keep working while Postgres is down. An uncached key that cannot be checked because the database is down gets **503 `tracker_unavailable`**, not 401. Keys are looked up by their SHA-256 hash; comparing digests this way leaks nothing useful through timing, so no separate constant-time compare is added.
- **Upstream connection failures return 502 `upstream_unavailable` (504 `upstream_timeout` on timeout) and are not recorded**, since no upstream status or usage exists.
- **Recording parses after the last byte is sent** (`doFinally` on the relay), so it never delays the response. Latency is measured to that point. A client disconnect marks the event `incomplete`.
- **The batch writer loads the whole `model_price` table once per batch.** The table is small, and this keeps prices current with no cache to invalidate.
- **Hikari `connection-timeout` lowered to 5 s** so the writer notices an outage fast and drops (and counts) the batch rather than blocking for the 30 s default.
- **Project key CLI is `--create-project=<name>`.** When that flag is present the app starts without a web server, prints the key once to stdout, and exits (code 0; 1 for a duplicate name; 2 for a bad name).
- **Redacting log converter** replaces Logback's `%m`/`%msg`/`%message` (`logback-spring.xml`). It masks `Authorization`, `x-api-key` and `X-Tracker-*` values, bearer tokens, and `sk-…`/`trk_…` keys. The proxy never logs these on purpose; the converter is the safety net the spec asks for.
- **Test-only dependencies added: `com.openai:openai-java` 4.112.0 and OkHttp `mockwebserver` 4.12.0** (pinned: Spring Boot 3.5 no longer manages OkHttp; 4.12.0 is the OkHttp version the SDK uses). Both are named in the spec's Testing section. A small `Await` helper is used instead of adding Awaitility.
- **Custom OpenAI-compatible providers (`TRACKER_CUSTOM_PROVIDERS`) wait for milestone 3**, as the spec's milestone list says.

## Milestone 3 – Anthropic, Responses API, custom providers

- **Anthropic usage fields verified on 2026-11-26** against the Messages API reference and the prompt-caching guide (platform.claude.com). `input_tokens`, `output_tokens`, `cache_read_input_tokens` and `cache_creation_input_tokens` match the spec. The docs define total input as `cache_read_input_tokens + cache_creation_input_tokens + input_tokens`, so `input_tokens` excludes cached tokens and is **stored as reported**. If `cache_creation_input_tokens` is missing, the per-duration breakdown `cache_creation.ephemeral_5m_input_tokens + ephemeral_1h_input_tokens` is used.
- **One cache-write price per model in v0.1.** Anthropic's docs price cache writes by duration: 5-minute entries at 1.25× the base input price, 1-hour entries at 2×. `model_price` has one `cache_write_per_mtok` column, and the seed file (milestone 8) will fill it with the **5-minute** price, Anthropic's default. 1-hour writes are therefore under-costed. Listed in the README under known limitations. A later migration can add a 1-hour column priced from `cache_creation.ephemeral_1h_input_tokens`.
- **Anthropic `output_tokens_details.thinking_tokens` is stored in `reasoning_tokens`** for display only. The spec's table says Anthropic has no reasoning field, but the current docs report one. Thinking is billed as output and is already inside `output_tokens`, so cost is unchanged.
- **Responses API usage fields verified on 2026-11-26** (developers.openai.com, Responses object): `usage.input_tokens`, `usage.output_tokens`, `usage.input_tokens_details.cached_tokens`, `usage.output_tokens_details.reasoning_tokens`. The reference page does not say whether `input_tokens` includes cached tokens. The spec says it does (as for Chat Completions), so the cached part is subtracted. The reference also lists `input_tokens_details.cache_write_tokens` (with 30-minute and 12-hour breakdowns). Like Chat Completions' field (milestone 2), it is **not recorded** in v0.1, because the docs do not say how it is billed.
- **Only `POST` to the exact endpoint path is recorded.** `GET /responses/{id}` is forwarded but not recorded, since it would double-count the original call. So are `/v1/messages/count_tokens` and `/v1/messages/batches` (batch APIs are out of scope).
- **Custom providers parse as OpenAI and are priced under their own name.** `usage_event.provider` is the configured name (e.g. `groq`), so a custom provider needs its own `model_price` rows. It never borrows OpenAI's prices, because the same model name can cost differently on another host.
- **`TRACKER_CUSTOM_PROVIDERS` is validated at startup.** Names must be lowercase slugs (`[a-z0-9][a-z0-9-]{0,31}`) and may not reuse `openai`/`anthropic`. URLs must be absolute `http(s)` with a host and no credentials, query or fragment. Any mistake stops startup rather than silently routing traffic elsewhere.
- **Integration tests share one Spring context** (`ProxyIntegrationTestBase`, with three MockWebServers for OpenAI, Anthropic and a custom provider), so the slower context start-up happens once.
- **Test-only dependency added: `com.anthropic:anthropic-java` 3.14.0** (uses OkHttp 4.12.0, the same as `openai-java`).
- **OkHttp / MockWebServer major bumps are ignored by Dependabot** (`com.squareup.okhttp3:*`, semver-major). MockWebServer 5 pulls in OkHttp 5, while both provider SDKs used in tests (`openai-java` 4.112.0, `anthropic-java` 3.14.0) are built on OkHttp 4.12; mixing them puts two incompatible OkHttp lines on the test classpath. PR #7 (4.12.0 → 5.5.1) was closed on 2026-11-27 for this reason. Revisit when the SDKs move to OkHttp 5; minor and patch updates still flow.
- **Anthropic credentials pass through in whichever header the client uses.** `anthropic-java` 3.14.0 sends `Authorization: Bearer …` (as the current API reference shows) rather than `x-api-key`. The proxy forwards both untouched and never logs either. Tests cover both forms.
- **Anthropic thinking tokens are already inside `output_tokens` (checked 2026-11-27).** The thinking-cost page says thinking is "billed as output tokens" and "`output_tokens` remains the inclusive, authoritative total used for billing"; `output_tokens_details.thinking_tokens` is a breakdown that is always ≤ `output_tokens`. Cost therefore uses `output_tokens` only, and a regression test uses the docs' example (348 output, of which 312 thinking).

## Milestone 4 – Attribution

- **The request path never touches the database for attribution.** The proxy works out an `AgentRef` (header slug, path slug, fingerprint hash, or `unattributed`), the run ID and tags in memory. The batch writer turns the `AgentRef` into an `agent.id` inside its insert transaction: `agent_alias` first (`slug` or `fp:<hash>`), then the agent. This keeps the milestone 2 guarantee that a database outage never affects a client call. It also matches the spec's "update last_seen in the batch writer, not per request".
- **Concurrency-safe creation through the database, not locks in Java.** Named agents use `INSERT … ON CONFLICT (project_id, name) DO UPDATE … RETURNING id`. Fingerprint agents use `INSERT … ON CONFLICT DO NOTHING`, then re-read the row by name: the same fingerprint means a concurrent creator (use it), a different one means a collision (try a longer name). This holds across several app instances, not just the single writer thread. Tests race 16 transactions at once.
- **Fingerprint names grow 4 → 6 → 8 hex characters on a collision,** as the spec says. They then continue to 12, 16, 24, 32 and 64, so a pathological project can never fail to name an agent. A name held by a merged agent's alias also counts as a collision.
- **The fingerprint is computed only when no header or path agent matched.** The prompt text exists only in local variables inside `Fingerprinter`. A test dumps every table in the schema as JSON and searches it for a marker string from the system prompt.
- **Chat Completions `developer` messages count as system prompt,** joined with `system` messages in request order. Content may be a string or an array of `{"type":"text","text":…}` parts (likewise for Anthropic `system` blocks); non-text parts are ignored.
- **Masking order is UUID → email → ISO date → number,** so a UUID or a date is not broken up into separate numbers first.
- **Merge locks both agent rows (`SELECT … FOR UPDATE`, in id order) and does everything in one transaction.** It re-points the old agent's existing aliases, adds aliases for its name and fingerprint, moves its events, widens first/last seen, and deletes it. A test makes the final `DELETE` fail with a trigger and checks that no alias or event change survived. Budgets on the merged-away agent are deleted with it (`ON DELETE CASCADE`); revisit in milestone 7. Rename and merge are service methods for now; the REST endpoints arrive in milestone 6.
- **Known race:** an event that the writer resolved to agent A just before A is merged away can re-create A, which can simply be merged again. Making the writer and merge fully serialise would put a lock on the hot path for a rare admin action.
- **Run ID:** 1–128 printable ASCII characters after trimming; anything else is ignored (debug log, value not logged). **Tags:** up to 10 per request in header order; the key is slugged and cut to 32; the value is 1–128 printable characters; the first occurrence of a key wins. Empty tags are stored as `NULL`, not `{}`.
- **Path-based project key `/proxy/k/{key}/{provider}/…`.** It is for clients that can only change a base URL; the header stays recommended, and when both are given the header wins. `k` is reserved and cannot be a custom provider name. Redaction:
  - the key segment is stripped before forwarding;
  - `ProxyRoute.toString()` masks it;
  - the optional access log (`TRACKER_ACCESS_LOG`, Reactor Netty) formats an already-redacted URI;
  - the Logback message converter and a new `%wEx` throwable converter mask `/proxy/k/<anything>` in every other log line and stack trace.

  Tests run with the access log and web/Netty DEBUG logging on, and assert that the key is in no log line while the masked access log line is present.
- **No REST/UI for agents yet;** `agent.display_name` is set only through `AgentService.rename` until milestone 6.

## Milestone 5 – Streaming

- **Streaming formats verified on 2026-11-27.**
  - *Chat Completions:* developers.openai.com, chat streaming events and `stream_options`. `include_usage` streams "an additional chunk ... before the `data: [DONE]` message" whose `choices` "will always be an empty array"; all other chunks carry `"usage": null`.
  - *Responses:* the reference page is several million characters long, with the streaming events section out of reach, so the wire names come from the official `openai-java` 4.112.0 SDK's generated event classes. They are `response.completed`, `response.failed` and `response.incomplete` (each with `type`, `sequence_number` and a `response` object carrying `usage`), and `error` (with `type`, `code`, `message`, `param`, `sequence_number`).
  - *Anthropic:* the streaming guide says `message_delta` usage counts "are *cumulative*". So the last value wins, including any input or cache fields a delta repeats.
- **Flushed per chunk.** `text/event-stream` responses are written with `writeAndFlushWith`, one flush per upstream chunk. A test throttles MockWebServer to 300 bytes per 300 ms and checks that the first `data:` line reaches the client in under 1.2 s, while the stream takes more than 2 s.
- **Bounded memory: 64 KiB head + 64 KiB tail per SSE line.** The tracker never holds more than the current line's first and last 64 KiB. Lines are usually tiny. The exception is the Responses `response.completed` event, which repeats the full output: its `type` and `model` are read from the head and `usage` from the tail. Unescaped `"usage":` can only be a real key, because quotes inside JSON strings are escaped. Tests feed a 20 MB `response.completed` line and a 16 MB, 200,000-chunk stream, and assert that memory stays within the window.
- **`stream_options.include_usage` injection is textual.** The field is inserted before the closing brace of the top-level object, so every other byte of the request is unchanged. It applies only to streamed Chat Completions on the OpenAI dialect (OpenAI and custom providers) that do not set `stream_options` at all. If the client set `stream_options`, with or without `include_usage`, the request is untouched and a stream without usage is recorded `incomplete` with zero tokens, as requested. A custom provider that rejects `stream_options` can be handled by turning the injection off globally (`TRACKER_OPENAI_INJECT_STREAM_USAGE=false`); a per-provider switch can come later.
- **What counts as a normal end.**
  - Chat: `[DONE]` *and* a usage chunk.
  - Responses: `response.completed`.
  - Anthropic: `message_stop`.

  Anything else (client disconnect, upstream drop, an error event, `response.failed`/`response.incomplete`, a missing usage chunk) records the event with `incomplete = true` and the usage seen so far. Mid-stream errors keep the HTTP status the stream started with (usually 200), since there is no separate error column.
- **Client disconnect cancels the upstream request.** The client write is cancelled, which cancels the upstream body subscription, and Reactor Netty closes that connection, so the provider stops generating. A test uses a JDK `HttpServer` streaming one chunk every 100 ms for 30 s. It resets the client socket after the third chunk and asserts that the upstream's next writes fail within seconds. A client that disconnects *before* the upstream responds cancels the upstream call too, but nothing is recorded, since there is no status or usage yet.
- **Upstream connection drops mid-stream are passed on, not hidden.** The response is already committed, so the proxy closes the client connection and the client sees a broken stream, exactly as it would talking to the provider directly. The event is recorded as incomplete.
- **A streamed request that gets a non-stream response** (e.g. a 400 JSON error) is recorded through the non-streaming path with `streamed = false`.

## Milestone 6 – Dashboard API

- **Scope: the API only.** Every `/api` endpoint in SPEC.md is built, including the ones whose behaviour belongs to later milestones, so the UI can be built against the whole surface:
  - Budgets have full CRUD, current-period spend and projection now. Alert evaluation, the webhook, the in-memory spend cache and enforcement come in milestone 7. The `enforce` flag is stored but has no effect yet, and `/alerts` lists whatever `alert_event` holds, which is nothing until then.
  - Prices can be listed (with the models seen without a price), added and recomputed now. The seed price file comes in milestone 8.
- **Spring Security for the dashboard API** (approved as a new dependency, `spring-boot-starter-security`). It replaced the first, hand-written version of sessions, CSRF and login checks with the same behaviour, and all 45 API tests passed unchanged.
  - *Scope:* one `SecurityWebFilterChain` matching `/api/**` only. The proxy, health and static UI paths never enter it, so proxied responses get no added headers and stay byte-for-byte what the provider sent. No form login, HTTP Basic, logout page or saved requests. Spring Security's Cache-Control writer is off, and every API response gets `Cache-Control: no-store`.
  - *Authentication:* `POST /api/auth/login` takes JSON and calls an `AdminAuthenticationManager`. It compares the SHA-256 digests of the given and configured passwords with `MessageDigest.isEqual`, so timing does not depend on where they differ. The security context is saved with `WebSessionServerSecurityContextRepository`, which also changes the session id (preventing session fixation). Being a `ReactiveAuthenticationManager` bean also stops Boot from creating its default user with a generated password that it would log; a check of the test logs confirms nothing is printed.
  - *Sessions:* Spring's `WebSession`, with three pieces of our own. `TrackerWebSessionStore` issues 32-byte `SecureRandom` ids (Spring's in-memory store issues UUIDs), keeps only the SHA-256 of each id, ends sessions after 12 idle hours or 7 days in total, holds at most 1,000 (dropping the oldest), and takes its time from the injected `Clock`. `SessionCookieResolver` writes `tracker_session` as HttpOnly, SameSite=Strict, Path=/, and Secure when the browser used HTTPS (including `X-Forwarded-Proto` from a trusted proxy). Sessions live in memory, so a restart signs the admin out.
  - *CSRF:* Spring's `CsrfWebFilter` with the token in the session. It uses a plain, unmasked token in the `X-CSRF-Token` header, generated from 32 random bytes. The UI reads it once from JSON, so BREACH-style masking adds nothing here. Calls from a session that is not signed in skip the CSRF check and get the 401 from authorization instead. Login has no token: it accepts only `application/json`, which a cross-site form cannot send, and the cookie is SameSite=Strict. A wrong or missing token gets 403 `csrf_token_invalid` in the API's JSON shape. The entry point (401 `unauthorized`) uses the same shape.
  - *Login rate limit:* Spring Security has none, so `LoginRateLimitFilter` is the first filter of the chain. It allows 5 attempts per minute per client IP as a sliding window. Every attempt counts, refused attempts are not added, and the 6th gets 429 `rate_limited` with `Retry-After`. Memory is bounded: idle entries are purged every minute, and the map is cleared above 100,000 IPs. Entries "in the future" are dropped, so a clock stepping back (NTP) cannot lock an IP out.
- **Request firewall scoped away from the proxy.** Spring Security's `StrictServerWebExchangeFirewall` runs on every request, not only the `/api` chain. Adding Spring Security made it answer proxy paths such as `/proxy/localllm//evil.example/v1/x` with 400, which a milestone 3 test caught. A firewall bean now keeps it strict for the dashboard, API and actuator, and skips `/proxy/**`: the proxy only ever calls the configured upstream base URL, never a host taken from the request, and must not answer with errors the provider would not have sent. Tests cover both sides.
- **`TRACKER_TRUSTED_PROXIES` (IPs or CIDR ranges).** The login limit needs the real client IP, but `X-Forwarded-For` can be sent by anyone. So forwarded headers count only when the TCP peer is a listed proxy. The client is then the rightmost `X-Forwarded-For` entry that is not itself a trusted proxy: entries further left were written by the client and could be forged. Entries must be IP literals. Anything else stops the walk, and no name is ever resolved: invalid octets such as `999.1.1.1` are rejected before Java could treat them as host names. `X-Forwarded-Proto: https` from a trusted proxy marks the cookie Secure. Invalid configuration fails at startup. This replaces the earlier advice to set `SERVER_FORWARD_HEADERS_STRATEGY=native`, which would trust forwarded headers from every client. Tests: `ClientAddressTest` covers the address logic. Two API test classes connect over a real socket, because the default test client has no peer address: with 127.0.0.1 trusted, two clients behind it are limited separately and a forged left-hand entry doesn't help; without trusted proxies, varying `X-Forwarded-For` doesn't escape the limit and `X-Forwarded-Proto` is ignored.
- **The admin password, session id and CSRF token never reach the logs, even at DEBUG.** A test with Spring web and Netty loggers at DEBUG first caught Spring's codec logging printing decoded bodies (`Decoded [LoginRequest[password=…]]`) and the encoded login response with its CSRF token. Both records now mask their own `toString()`, and the log redaction safety net also masks `password`, `secret` and CSRF-token values. `AuthApiTest` captures the output and asserts that none of the three appears.
- **`GET /api/auth/session` is an extra endpoint** not in the spec's table. The UI needs it to recover its CSRF token after a page reload.
- **One error shape everywhere under `/api`**: a `WebExceptionHandler` that runs before Boot's default handler turns validation, malformed JSON, unknown fields, bad path or query values, 404 and 405 into `{"error":{"code","message"}}`. Messages name the field and never echo the value sent. Unknown JSON fields are rejected globally (`spring.jackson.deserialization.fail-on-unknown-properties=true`); the proxy is unaffected because it never binds bodies to classes.
- **Money as decimal strings with a fixed scale:** costs have 8 decimal places (the `NUMERIC(14,8)` column), limits 2, prices 6. Shares and rates are fractions with 4 decimal places, e.g. `"0.4170"`, and `null` when the denominator is zero. Unpriced events count as zero cost and are reported separately (`unpricedRequests`, `unpriced`).
- **Time:**
  - `from`/`to` are ISO-8601 instants or dates. A date means midnight in `TRACKER_TIMEZONE`.
  - The default range is the last 14 days up to now, and the longest range is 400 days. `interval=hour` allows at most 31 days.
  - `TRACKER_TIMEZONE` is introduced now, not in milestone 7, because day buckets and budget periods need it. Postgres groups events into 15-minute UTC slots, and Java maps each slot to its hour or day in the zone and fills empty buckets with zeros. It uses `atStartOfDay`, so DST days are right. Every zone in use today is offset from UTC by a multiple of 15 minutes, so a slot never straddles a local boundary.
  - Tests run with Asia/Kolkata, where hours start at :30 UTC.
- **Change vs the previous period** compares cost with the equal-length range just before `from`, as a fraction (`"1.1000"` = +110 %). It is null when the previous period cost nothing.
- **Incomplete calls are their own count** (`incomplete`, `incompleteRate`) beside `errors`/`errorRate` (status ≥ 400). The two are independent: a stream cut off mid-way keeps its 200 status.
- **Average cost per run** = the cost of calls that carry a run id ÷ the number of runs. Calls without a run id don't dilute it.
- **Budget projection:** spend so far ÷ elapsed time × period length, with elapsed time floored at one hour so the first call of a day doesn't project wildly. The projected alert date is when the same rate reaches `alert_pct`, if that is inside the period. Spend is read from `usage_event` on demand, only when the project has budgets. On the summary and agents endpoints it is tagged in the same pass as the range (see Performance); the budgets endpoints use one scan from the start of the month. Milestone 7's in-memory spend can replace it.
- **Runs:** a call's `created_at` is when it finished (milestone 2), so a call started at `created_at − latency_ms`.
  - A run starts with its earliest call start and ends with its latest call end, and `durationMs` is the difference. Waterfall offsets are measured from the run start.
  - The list is ordered by last activity, newest first, with run id as a tie-break, and is limited to the range (default 14 days). The page is found by walking the range's events backwards from the newest, through `ue_project_time`, 1,000 at a time. Only the runs met on the way are aggregated, through `ue_run`. The walk stops once 50 runs are known to end after the walk position, because any run not met yet ends at or before it. A page therefore costs a few thousand index entries, not a `GROUP BY` over every run in the range. A test pages through 3,000 interleaved runs and compares the result with a plain `GROUP BY … ORDER BY`.
  - The cursor is opaque: base64url of the last row's end time and run id. Paging uses a row comparison in `HAVING`, so ties never repeat or skip a run.
  - Run detail returns at most 2,000 calls, with `truncated` set when there are more.
- **Agents with no calls in the range still appear**, with zeros, so a newly renamed or quiet agent doesn't vanish from the Agents screen.
- **Key rotation takes effect at once on this instance.** The new hash replaces the old one in the table, and the proxy's key cache evicts the project's entries. A generation counter stops an in-flight refresh or lookup from putting the old key back. Other instances would stop accepting the old key at their next 30 s refresh, but v0.1 runs one instance.
- **CSV export streams.** It uses a read-only transaction with a server-side cursor (fetch size 1,000) and is emitted 500 rows per chunk through `Flux.generate`. Memory stays flat, and a client that stops reading stops the query.
  - Columns are fixed and include the agent's name and source, not its id.
  - Values are RFC 4180 quoted. A value starting with `= + - @`, tab or CR gets a leading apostrophe, because run ids and tags come from request headers and could otherwise carry spreadsheet formulas.
- **`/api/status` `lastEventAt`** is the newest event by primary key (no extra index needed), or, with `?projectId=`, the newest event of that project via `ue_project_time`. If the database is down, it still reports drops and queue depth.
- **Recompute** walks the primary key in batches of 5,000, one short statement per batch. With `all=false` it prices rows that have no cost; with `all=true` it re-prices every row in the range, and an event with no matching price is set back to null. One recompute runs at a time; a second gets 409.
- **`--seed-demo[=name]` with optional `--seed-demo-events=n`** (default 25,000, at most 5,000,000) writes straight to the database in one transaction, then runs `ANALYZE`.
  - It creates 4 agents: two by path, one by header, and one fingerprint agent that first appears 7 days in.
  - It uses 4 models, runs of 2–11 calls (triage first), standalone calls, about 0.5 % errors (429/500/529/400), about 1 % incomplete streams, and cache reads and writes.
  - Traffic has a weekday and daytime rhythm in `TRACKER_TIMEZONE`, and grows 45 % over the month.
  - It adds a monthly project budget and monthly budgets for the three named agents, sized from the generated spend.
  - Costs come from the price table when it has the model. Otherwise they use placeholder rates in `DemoData.ILLUSTRATIVE_RATES`, which are labelled as not provider prices and never written to `model_price`, so the milestone 8 seed file is not blocked by fake rows.
  - Like `--create-project`, it runs only when its flag is given, with no web server, and exits.
- **Performance (1M events, under 500 ms per call).** No new index was needed: every query is bounded by project and time and uses `ue_project_time` (or `ue_run`). The work went into doing one cheap pass per endpoint:
  - *One pass, several windows.* The summary needs the range, the previous period and, if there are budgets, the current budget day and month. These are boolean group keys in a single scan (`GROUP BY agent_id, in_range, in_previous, in_month, in_day`), not separate scans. The agents endpoint does the same per agent and model.
  - *No `DISTINCT` over the range.* `count(DISTINCT run_id)` and `count(DISTINCT agent_id)` sort every row. Active agents now come from the small grouped result. Runs are counted with `GROUP BY run_id` in a subquery, which is a hash aggregate.
  - *Cheap buckets.* `date_trunc(…, zone)` per row costs a time-zone conversion for every event. `floor(date_part('epoch', created_at) / 900)` is plain arithmetic, and Java maps the few thousand slots to local buckets.
  - *Runs by walking the index* (above).
  - *A plan per query.* PostgreSQL switches a prepared statement to one generic plan after five executions. With ranges from an hour to months, that made 30-day calls jump from 0.43 s to 1.4 s, so the pool sets `plan_cache_mode = force_custom_plan` on each connection. Planning costs well under a millisecond here.
  - *The demo seed runs `VACUUM (ANALYZE)`*, as autovacuum would on a live table, so index-only scans need no heap fetches and autovacuum doesn't start in the middle of a measurement.
  - Measurement: `./gradlew :backend:perfTest` (manual, excluded from `test`), and the manual `perf.yml` workflow on a standard GitHub runner (4 vCPU, stock Postgres 16 in Testcontainers). Both seed 1,000,000 demo events over 30 days (224k runs) and time each endpoint over HTTP: one warm-up, then 5 calls. On the development laptop the timings were unusable, because the machine was heavily throttled: a plain 10M-iteration Python loop took 4–5 s instead of about 0.6 s. The reference numbers therefore come from the runner, [perf run 45991346490](https://github.com/hrushi2311/LLM-Cost-Tracker/actions/runs/45991346490). Slowest of 5 calls:

    | Endpoint | 14 days | 30 days |
    |---|---|---|
    | summary | 289 ms | 360 ms |
    | timeseries (agent/day) | 286 ms | 432 ms |
    | timeseries (model/hour) | 324 ms | – |
    | agents | 259 ms | 274 ms |
    | models | 136 ms | 196 ms |
    | runs, first page | 14 ms | – |

    Before the changes above, the first runner measurement had the summary at 593 ms (14 days) and at 1.47 s (30 days).
  - The spec's rollup table stays out of v0.1, as SPEC.md asks.

## Milestone 6 – Dashboard UI

- **Stack as specified:** Vue 3, Vite, TypeScript, Vue Router and Chart.js, plus Vitest and Playwright for tests. `@vitejs/plugin-vue` and `vue-tsc` are part of the Vue, Vite and TypeScript toolchain.
  - TypeScript is held at 5.9: TypeScript 7 was just out and `vue-tsc` does not support it yet. Dependabot ignores TypeScript majors.
  - Vue Router is held at 4.6, whose API is long established; 5.x is a new major.
  - No `@types/node`: the Playwright files are not part of the app's typecheck, and Playwright compiles them itself.
- **Fonts:** Inter and JetBrains Mono are bundled from `@fontsource/inter` and `@fontsource/jetbrains-mono` (approved after milestone 6). Both are SIL Open Font License 1.1, which allows bundling. Only the Latin subsets of the weights in use are imported (Inter 400/500/600, JetBrains Mono 400/600, about 115 KB of woff2). The licence texts are served at `/licenses/`, and `THIRD_PARTY_NOTICES.md` lists them.
- **Served from the jar:** Gradle packs `frontend/dist` into `static/` when it exists. The Dockerfile has a `node:22` stage that runs `npm ci && npm run build`. Hash routing (`/#/agents`) means the server only ever serves `index.html` at `/`, with no SPA fallback rules near the proxy's paths.
- **UI security headers:** dashboard pages (not `/proxy`, `/api` or `/actuator`) get `Content-Security-Policy: default-src 'self'; script-src 'self'; …; frame-ancestors 'none'`, plus `nosniff`, `X-Frame-Options: DENY` and `Referrer-Policy: no-referrer`. A test checks that proxy responses get none of them.
- **Agent colours:** a fixed 8-colour palette, assigned by first seen, then name, across all of the project's agents, so an agent keeps its colour on every screen and in every range. Unnamed fingerprint agents are grey; naming one gives it a colour. The colours therefore depend on the data, not on the order in the design canvas.
- **Overview "Requests" tile:** errors (status ≥ 400) and incomplete calls are shown side by side, each with its rate and count.
- **Ranges:** "last N days" means midnight N−1 days ago in `TRACKER_TIMEZONE`, up to now, so today counts as a day. The Runs list covers the last 30 days.
- **Empty state:** a project that has never recorded a call (no events in the range and no last event) shows the Connect steps instead of empty charts.
- **"Reveal" on Connect app:** only the hash of a key is stored, so the Reveal and Copy buttons appear only while a key just created or rotated is held in that browser tab. Otherwise they are not shown, and a note says that keys are shown once and that rotating gives a new one. Rotate asks for confirmation first, because the old key stops working at once.
- **Set budget on Agents:** creates or edits the agent's monthly budget through the budgets API. Alerts and enforcement come in milestone 7.
- **Playwright smoke test (`frontend/e2e`)** runs in CI against the Docker image with `--seed-demo` data. It signs in (after a wrong password), opens Overview, Agents (with the rename dialog), Runs and Connect app, checks the phone layout, then creates a project and checks that its key is shown once and its Overview shows the empty state. It saves a screenshot of each screen as a CI artifact. The screenshots in `docs/screenshots/milestone-6/` come from the same test, run locally against a seeded stack.

## Milestone 6 – Real-provider smoke test

- **`scripts/smoke-test`** (bash and curl) makes one normal and one streaming call per provider through a running tracker, under its own run ID and the agent `smoke-test`.
  - *Keys:* read from environment variables only. They are piped to `curl -H @-`, so they appear neither in the process list nor in the output. Provider error bodies are shown on failure; they hold no completion text.
  - *Models:* `OPENAI_MODEL` and `ANTHROPIC_MODEL` choose them; the defaults are small models. Requests are capped at 16 output tokens.
  - *Optional check:* with `TRACKER_ADMIN_PASSWORD` set (and `jq` installed), it signs in and prints the recorded run.
- **Checked without real keys:** I pointed a tracker container at a local mock serving the test fixtures, and ran the script with fake keys, with and without `jq`. All 4 calls passed. The mock confirmed that the keys arrived unchanged, that no `X-Tracker-*` header reached it, and that `include_usage` was injected only on the OpenAI stream. The run was recorded with 4 events, 2 of them streamed. Running it with real keys is left to whoever holds them.

## Milestone 7 – Budgets and alerts

- **Spend in memory (`BudgetTracker`).** Each budget keeps its current period (start date) and spend.
  - *Updates:* the batch writer adds each batch's costs right after its transaction commits. The whole state is reloaded from `usage_event` at startup (`ApplicationReadyEvent`) and every 60 s, and right away after any budget change or merge made through the API.
  - *Exactly-once counting:* the writer's commit plus the in-memory update, and the reload's read plus swap, run under one lock. A batch is therefore counted exactly once: either it committed before the reload read the database, or it is added after the reload. The writer waits for a reload's query (milliseconds to a few hundred at 1M events), which is acceptable once a minute.
  - *Failures:* a failed reload keeps the current figures and logs a rate-limited warning.
- **Periods** are the day or month in `TRACKER_TIMEZONE` containing the call's `created_at`.
  - An event in a later period than a budget's state starts the new period from that event. An event from an earlier period (a late batch) no longer counts in memory. The next reload recomputes from the database anyway.
  - Enforcement treats a state from a period that has ended as zero spend, so a block lifts at local midnight even before a reload.
  - Tests use Asia/Kolkata: calls at 23:59 and 00:01 local time land in different days, and on Nov 30 and Dec 1 in different months. This holds in memory, in the reload, and for enforcement, which lifts at 00:00:01 local time.
- **Alerts, exactly once per budget per period.**
  - *How:* after each batch, each affected budget is checked. Reaching `alert_pct` inserts a `threshold` row and reaching 100% an `exceeded` row, using `INSERT … ON CONFLICT (budget_id, period_start, kind) DO NOTHING RETURNING`. Only the call whose insert created the row delivers the alert. Several batches crossing at once, other instances, and reloads therefore cannot alert twice.
  - *Repeat inserts:* an in-memory set of known alerts avoids re-inserting on every later batch.
  - *Reloads check too:* a budget that is created or lowered below what is already spent alerts at once.
  - *Proof:* the concurrency test runs 16 threads writing batches at the same instant. It checks one `threshold` and one `exceeded` row per budget (for a project budget and an agent budget) and exactly one webhook delivery per alert.
  - *Rounding:* `spent_usd` is rounded to cents, as the column holds.
- **Alert delivery (`AlertNotifier`).**
  - *Log:* a `WARN` line goes to the application log.
  - *Webhook:* if `TRACKER_ALERTS_WEBHOOK_URL` is set, a JSON POST with SPEC.md's fields (`text`, `project`, `agent`, `period`, `limit_usd`, `spent_usd`, `kind`), plus `period_start` and `budget_id`. The text uses Slack's `:warning:` emoji code, so it shows as an icon in Slack.
  - *Retries:* delivery is fire-and-forget on Reactor Netty, retried 3 times with exponential backoff (1 s, 2 s, 4 s, with jitter; capped at 30 s), with a 10 s timeout per attempt, then a `WARN` with the HTTP status or exception class.
  - *Never blocks the writer:* a test with a webhook that takes 5 s to answer shows the batch write returning in under 2 s.
  - *Test endpoint:* `POST /api/alerts/test` makes one attempt, with no retries, and returns `{delivered, status, error}`. Without a webhook configured it returns 400 `webhook_not_configured`.
- **The webhook URL is a secret.** Slack-style URLs carry the token in the path.
  - The tracker never logs it: logs show the host only, and `TrackerProperties.toString()` masks the path.
  - A test with Spring's web and Netty loggers at DEBUG caught `WebClient` logging the full request URL. The configured webhook's path and query are now registered with the log redaction filter, which masks them in every log line whichever library writes it.
- **Enforcement.**
  - *Where:* in the proxy after the project key is checked and before anything is forwarded, using memory only. If the project has an enforced budget, the request's agent is resolved through `AgentDirectory`: header, path, fingerprint and aliases, in the same order as the batch writer. Then exceeded enforced budgets that apply (the project's own, or that agent's) answer 429.
  - *Response:* `{"error":{"type":"budget_exceeded","message":"…","budget_id":"…"}}`. It uses `type` rather than the tracker's usual `code` because the spec defines it this way, and because it matches the providers' own error bodies, which the SDKs already parse.
  - *Scope:* every path of the project is covered, recorded endpoints or not. A blocked call is not recorded, since nothing was sent, but it counts in the `tracker.requests.blocked` metric.
  - *Overshoot:* spend is counted after calls complete, so calls in flight can push an enforced budget slightly past its limit. The README says so.
- **`AgentDirectory`** is an in-memory copy of agents and aliases per project. It is reloaded with the spend, updated by the batch writer with every agent it resolves (so a new agent is known after its first batch), and reloaded after merges. An agent the directory doesn't know yet cannot have a budget, so only project budgets can apply to it.
- **Merging agents keeps budgets.** This replaces the cascade deletion.
  - Inside the merge transaction, each of the merged agent's budgets (day, month) moves to the target if the target has none for that period. Otherwise the target's budget is kept and the merged one is deleted with the agent.
  - A moved budget keeps its id and alert history.
  - `POST /api/agents/{id}/merge` returns the target agent plus `movedBudgets` and `droppedBudgets`, and the Agents screen shows a sentence saying which happened.
- **Dashboard.**
  - *Banner:* on every screen, one line per budget with an alert in the running period (exceeded first). It says whether calls are being refused, links to the agent, and can be dismissed for the browser session. It refreshes with the 10 s status poll.
  - *Budget card:* shared by Overview and the Agents detail panel. It shows spent and limit, a bar with the hatched projection to the period's end and the alert marker, and either "Expected to cross the 80% alert around Nov 27", "Past the alert" or "Over budget". Enforced budgets carry an "Enforced" or "Blocking calls" badge.
  - *Set budget* has a "Block calls once the budget is exceeded" option.
  - *Spend figures:* the dashboard keeps reading spend from the database (exact, at any time), not from the in-memory copy, which only drives alerts and enforcement.
- **Test infrastructure:** the shared Postgres test container gets up to 3 minutes to start, instead of Testcontainers' 60 s default, after a slow Docker host timed out locally.

## Milestone 8 – Prices and export

- **Where the seed prices come from.**
  - *Pages:* opened on 2026-12-07 during this session: OpenAI's https://platform.openai.com/docs/pricing, which redirects to https://developers.openai.com/api/docs/pricing, and Anthropic's https://platform.claude.com/docs/en/about-claude/pricing.
  - *Transcription:* every figure was copied from those pages, none from memory. Each row records `source_url` and `checked_on`.
  - *Anthropic model IDs:* the pricing page lists display names only, so the API IDs come from the official models overview (`claude-fable-5-2`, `claude-opus-5-5`, `claude-sonnet-5-5`, `claude-haiku-5-5`) and from the model IDs page's examples (`claude-opus-4-6`, `-4-7`, `-4-8`, `claude-opus-5`, `claude-sonnet-4-6`, `claude-sonnet-5`, `claude-haiku-4-5` / `claude-haiku-4-5-20251001`).
  - *Left out:* models whose price is on the page but whose API ID is not on any official page opened: Mythos 5.2, 5.1 and 5 (limited availability), Fable 5.1, Fable 5, Opus 4.5, 4.1, 4, Sonnet 4.5 and 4. The seed file lists them too, so users can add them by hand. A second, full read of the models overview the same day confirmed it: its "All models" table lists these models without an ID column, and only Fable 5.2, Opus 5.5, Sonnet 5.5 and Haiku 5.5 have IDs on that page.
- **Which price columns.**
  - *Tier:* the standard tier only.
  - *OpenAI:* `cache_read` is "Cached input". A "-" on the page (the -pro models) means no cached price, so the column is left empty and the tracker charges cached tokens at the input price. OpenAI does not charge for cache writes and never reports cache-write tokens, so `cache_write` is empty.
  - *Anthropic:* `cache_read` is "Cache hits and refreshes" and `cache_write` is "5m cache writes", as asked. The 1-hour write price is not stored (README, Known limitations).
  - *Long context:* gpt-5.4 and later have short- and long-context prices (above 272K input tokens), and Claude Haiku 5.5 has two prompt-length rows (up to and over 100K tokens). The seed uses the lower, standard row, and the README lists this.
- **`effective_from: 2000-01-01` ("baseline").**
  - *Why:* the pages show today's price, not when it started. Seeding from the check date would leave every earlier call unpriced, and a recompute could never fill them.
  - *Meaning:* the first seeded price applies to all earlier calls, and Settings shows such rows as "Baseline". A later change to the seed file adds a row with the date of the change. Shipped rows are never edited, because insert-if-absent would ignore the edit.
- **Prefix rows and dated snapshots.**
  - *The problem with the spec's rule:* SPEC.md says the longest stored name that is a prefix of the model matches. With real prices loaded, that rule misprices other models. `gpt-4.1` would price `gpt-4.1-nano`, `o3` would price `o3-mini`, and `claude-opus-5` would price a future `claude-opus-5-6`. Such a model would get a wrong cost instead of showing as unpriced, which defeats the "unpriced models are highlighted" flow.
  - *The narrower rule:* a stored name matches a longer model name only when the remainder is a dated snapshot suffix: `-YYYY-MM-DD` (OpenAI), `-YYYYMMDD` (Anthropic) or `-MMDD` (older OpenAI names). This keeps the spec's own example (`gpt-4o-2024-08-06` matches `gpt-4o`).
  - *Prefix rows:* the base-name row of a model with dated snapshots is its prefix row. The dated names listed on the official pages are recorded in that row's `snapshots` field, and a test resolves each of them to its row.
- **Seed loading.**
  - *When:* `SeedPrices` runs when the application context starts, after Flyway, because JdbcTemplate waits for migrations. The server does not accept traffic before then.
  - *How:* `INSERT … ON CONFLICT (provider, model, effective_from) DO NOTHING` per row. A row that exists stays exactly as it is, seed or user, whatever its values. Tests cover a seeded row edited in place, a user row under a seed row's key, and a later user row for a seeded model; all three survive a restart.
  - *Parsing:* YAML numbers and dates are read as strings and become `BigDecimal` and `LocalDate`, never doubles. A malformed seed file, with a duplicate key, a negative price, too many decimals or a non-https source, stops startup. The file ships in the jar and is tested, so that means a broken build.
  - *SnakeYAML:* the YAML parser is part of `spring-boot-starter`, which already parses `application.yml`. No dependency was added.
- **Recompute runs in the background, with progress.**
  - *API:* `POST /api/prices/recompute` now starts the job and answers 202 with the progress, and `GET` returns it (state, total, examined, updated, still unpriced). Before, the POST blocked until the end. A second start while one runs gets 409.
  - *Safe under traffic:* the job counts and walks only events up to the highest id at its start, in id order, 5,000 per batch. Each batch is one short `UPDATE … FROM unnest(ids, costs)` that touches only `cost_usd`.
    - *Later events:* events written meanwhile are priced by the batch writer, which reloads the price table for every batch, so they already use the new price.
    - *The walk ends:* unpriced traffic keeps arriving, but the walk stops at its starting id.
    - *Test:* a thread writes priced and unpriced calls through the real batch writer for the whole run. The test checks that all 12,001 old events and every new one end up priced, that the job ends, and that a second start gets 409.
  - *Budgets:* spend changes when costs are filled in, so the budget tracker reloads at the end, and an alert fires if a budget has now crossed its line.
  - *Progress:* the job is one at a time per instance and kept in memory. A restart loses it, but not the work already done: every finished batch is committed, and running it again continues where it stopped.
- **Settings screen.**
  - *Unpriced models:* highlighted at the top, with calls, first and last seen, and an "Add price" button. The dialog is prefilled with the model and, as its start date, the day the model was first seen, so the recompute covers all of its calls.
  - *Recompute:* a button with a progress bar.
  - *Price table:* searchable, with the source of each row (Seed or Added here).
  - *Budgets:* create, edit and delete, for the project or any agent.
  - *Webhook:* "Send test alert".
  - *From Overview:* an unpriced model in "Cost by model" links straight to the dialog.
- **Demo data has one unpriced model.**
  - *Why:* `--seed-demo` used to price every call, so the acceptance flow had nothing to show. Now about 5% of triage-agent calls use `acme-preview-1`, a made-up name that has no price anywhere.
  - *Smoke test:* the Playwright test adds its price from Overview's link, recomputes, and checks that "0 still unpriced" appears and that the Unpriced models section has disappeared.
- **CSV export.**
  - *Streaming:* unchanged, a server-side cursor (fetch size 1,000) written as it is read. A new test reads only the first chunk of a 200,000-row export, cancels, and checks that the database connection returns to the pool.
  - *Formula injection:* covers every text cell. That is agent name, the new `agent_display_name` column (typed by users), run ID, model, provider, endpoint and tags. A cell starting with `=`, `+`, `-`, `@`, tab or CR gets an apostrophe and is always quoted, as OWASP recommends.
  - *Tags:* exported as one JSON object cell, which starts with `{`.
  - *Test:* covers each dangerous first character in each user-controlled column, parsing the CSV back with an RFC 4180 reader.
- **Secret scan.**
  - *Scan:* gitleaks v8.30.1 (official image `ghcr.io/gitleaks/gitleaks`) was run over the whole history (`--log-opts=--all`, 29 commits). It scanned 25; the other four are three empty merges and a commit with only PNG screenshots.
  - *Finding:* one, `generic-api-key` on `trk_9f8e7d6c5b4a` in `RedactingMessageConverterTest`. That is a made-up key, there to prove the log filter masks keys, so it is recorded by fingerprint in `.gitleaksignore`.
  - *Result:* with that one ignored, the history and the milestone 8 changes have no findings.
- **Flaky alert-order assertion (milestone 7 test).** Threshold and exceeded alerts are separate asynchronous POSTs, so under load they can reach the webhook in either order. `BudgetAlertsIntegrationTest` now finds each alert by `kind` instead of by arrival order. Delivery itself is unchanged.

# HTTP API contract v1

All endpoints use HTTPS outside local development. Base path `/api/v1`. JSON uses camelCase and UTC ISO 8601 timestamps. Scan IDs are UUIDs. Send `Cache-Control: no-store` on scan and history responses. Responses never include private GitHub metadata or raw provider bodies.

| Method and path | Request and response |
| --- | --- |
| POST `/scans` | JSON `{"repository":"owner/repo"}`. Accept an equivalent GitHub HTTPS URL. Limit body to 2 KiB. Return 202 and `Location: /api/v1/scans/{id}` with the status DTO. Each accepted submission creates a distinct scan. The frontend never retries POST automatically. Public visibility is verified by the worker before any content reads. |
| GET `/scans/{id}` | 200 with status DTO. Poll every two seconds while active, honor 429 retry timing and stop when terminal. |
| GET `/scans/{id}/results` | 200 with terminal result DTO, including failure summaries. Return 409 `SCAN_IN_PROGRESS` while active. |
| GET `/scans/{id}/export` | Same terminal result DTO with `Content-Type: application/json` and `Content-Disposition: attachment; filename="devguard-{id}.json"`. Same in-progress contract. |
| GET `/scans?repository=owner%2Frepo&limit=10` | 200 `{"items":[...]}` with up to 20 terminal status summaries, default 10 and allowed range 1–20. Orders by finished time descending and then UUID descending. Excludes scans finished at least seven days ago. Only include scans that passed the public check. Use exact normalized repository slug. Empty history returns an empty list. |

`GET /ready` returns HTTP 200 with `{"status":"ready"}` when the database connection validates, or HTTP 503 with `{"status":"unavailable"}` when it does not. Both responses use `Cache-Control: no-store`.

## Status and result payloads

- Status fields are `id`, normalized requested `repository`, `state`, `acceptedAt`, `deadlineAt`, nullable `finishedAt`, nullable `commitSha`, nullable `reasonCode` and nullable `score` (the numeric headline value). Failed public validation echoes only the submitted identifier after sanitization.
- State transitions are `accepted → running → completed|partial|failed|rejected`. The expiry sweep may also transition `accepted → failed`. All checks complete yields `completed`. At least one trustworthy outcome plus a coverage gap yields `partial`. Use `failed` when the run has no trustworthy outcomes or recovery expires it. Use `rejected` for input that resolves to unavailable or nonpublic metadata. Terminal rows never return to active states.
- Results include `schemaVersion`, the status DTO as `scan`, `rulesetVersion`, `policyVersion`, `scope`, `checks`, `findings` and nullable `scoreBreakdown`. Scope exposes effective caps, observed counts, whether the tree was complete, and omission reasons. Checks include ID, outcome, reason codes and safe counts such as packages evaluated and paths inspected.
- Findings expose `id`, `checkId`, `ruleId`, `severity`, `severitySource`, safe message and evidence. Evidence may include a safe path and 1-based line or validated package ecosystem/name/version and advisory ID. Missing values are null or omitted as documented for each finding type. Sort by severity descending, then rule and stable finding key. A score breakdown includes value, provisional flag, evaluated weight, earned points and per-check deductions and status.
- A known deadline before finalization is exposed as `DEADLINE_EXCEEDED`. Preserve partial results if available and persisted within the deadline. Recovery expires abandoned work as failed.

## Errors

Use `{"error":{"code":"INVALID_REPOSITORY","message":"Enter a GitHub repository URL or owner/repo.","requestId":"..."}}`. Reason codes are stable; messages come from service templates.

| HTTP | Codes and handling |
| --- | --- |
| 400 / 413 | `INVALID_REPOSITORY`, `INVALID_REQUEST` or `REQUEST_TOO_LARGE`. |
| 404 | `SCAN_NOT_FOUND` for unknown or expired IDs. |
| 409 | `SCAN_IN_PROGRESS` for active results or export. |
| 429 | `RATE_LIMITED`, `SCAN_CAPACITY` or `PROVIDER_COOLDOWN`. Include `Retry-After` seconds. |
| 503 | `SERVICE_UNAVAILABLE` for persistence or service health failures. No scan ID if acceptance could not be persisted. |

Worker failures after acceptance are represented by terminal status and reason codes, including `REPOSITORY_UNAVAILABLE`, `GITHUB_HTTP_ERROR`, `GITHUB_INVALID_RESPONSE`, `GITHUB_TIMEOUT`, `GITHUB_UNAVAILABLE`, `PROVIDER_COOLDOWN`, `OSV_UNAVAILABLE`, `DEADLINE_EXCEEDED` and `LIMIT_REACHED`. Keep source-specific check reasons even when another check succeeds.

Secret evidence may include `context: "test_or_fixture"` based on the file path. This identifies a likely test location. The finding retains its severity, and the credential match is redacted. Earlier reports may omit the field.

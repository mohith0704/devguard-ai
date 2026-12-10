# Codex evidence for Stage 3 Build, Part 1

December 10, 2026 · Codex, based on GPT-6 per the session identity

## Scope and capabilities

Verified remote main at `4bfc24d69a79d5a901412c907fa487fe31b4455b`, read the Stage 1 and Stage 2 documents, and branched as `build/backend-scan-lifecycle`. Used shell and Git, the managed cloud runtime, the Maven Wrapper, Docker, and JUnit to implement and validate the Spring Boot backend and PostgreSQL migration.

POST `/api/v1/scans` persists acceptance and GET `/api/v1/scans/{id}` reports status. Admission reserves one of two workers before accepting work and applies shared request buckets, a global start cap and GitHub cooldown. Each scan has a 60-second deadline with a publication reserve, and the recovery sweep finalizes expired rows. The adapter verifies public visibility, resolves the default branch to a commit and records its root tree SHA. No repository files are fetched or executed. Successful pinning yields `partial` with `CHECKS_NOT_IMPLEMENTED`, a null score and five skipped check rows.

## Verification

| Check | Observed result |
| --- | --- |
| Maven Wrapper `clean verify` | Build succeeded with Temurin 17.0.21.1, Spring Boot 3.5.16 and Maven 3.9.11. 29 tests passed, zero failures, errors or skips. |
| PostgreSQL 17.12 | Flyway applied V1 on a fresh disposable database. Integration tests exercised HTTP acceptance and status, partial and rejected publication, skip rows, deadline recovery and preservation of a terminal result against a late write. |
| Deterministic GitHub fixture | Covered encoded branch pinning, equivalent private and missing errors, redirects, oversized responses and provider cooldown. |
| Packaged service smoke | Ran the jar against PostgreSQL and submitted the public DevGuard AI repository without a GitHub token. POST returned 202, and GET returned `partial`, `CHECKS_NOT_IMPLEMENTED`, commit `4bfc24d69a79d5a901412c907fa487fe31b4455b` and a null score. The commit matched GitHub main at the time of the check. |

The preinstalled compiler rejected release 17. Validation used Temurin 17 from its official container image and PostgreSQL from the official PostgreSQL image. Maven needed the managed HTTPS proxy and cloud Java trust store. TLS verification remained enabled. The first database integration run found a constraint that rejected accepted scans with a null commit SHA. The constraint was corrected and the full suite passed on a new database.

## Remaining scope

Tree and blob ingestion, repository checks, scoring, OSV, results/history/export endpoints, and frontend work remain outside Part 1. The rate limiter uses a shared client bucket until trusted proxy identity is configured. Deployment provider behavior and hosted quotas remain unverified.

# Stage 3 Build, Part 2

December 10, 2026 · Codex, based on GPT-6 per the session identity

Verified merged main at `818495b122a199bc473210de461efc09aa7fc000` and inspected the repo guidance, architecture, API contract, backend and test suite. Used Git, shell tooling, Maven Wrapper, a disposable PostgreSQL container, controlled HTTP fixtures and a local application process.

- Added recursive tree requests by the commit's root tree SHA and raw blob requests by validated blob SHA. Verified each raw blob's Git object hash and size. The scan honors the documented tree, blob, byte, time and finding caps and stops calling GitHub during provider cooldown.
- Added deterministic secret-signature, workflow-pinning, root README and test-path checks. Source bytes and raw matches stay in memory during inspection. Evidence uses a safe path where possible, line numbers or a workflow occurrence index. An incomplete inventory cannot support absence findings.
- Added Flyway V2 for check paths and a transaction that publishes sanitized findings and check outcomes with terminal state. The results endpoint returns terminal data and responds with `SCAN_IN_PROGRESS` for active scans.
- Kept dependency analysis deferred. Scans with usable results remain partial and scores are null. Secret checks match only the documented signature families. Workflow aliases and invalid structures can make coverage incomplete. Binary files, LFS pointers, symlinks and gitlinks are outside file-content scope. Test paths indicate presence only.

Maven Wrapper `clean verify` succeeded on Temurin 17.0.21.1 with PostgreSQL 17.12 and both Flyway migrations. **40 tests passed, zero failures, errors or skips.** Tests cover SHA-pinned requests, unsafe YAML, cap enforcement, truncated inventory, synthetic credential non-disclosure, API status and results, rollback on failed publication, and expiry recovery. An initial tree-cap test used an unordered fixture whose SHA could occur after the cut-off. The fixture now uses GitHub's observed response order for prefix retention. The scanner still fails closed if a capped prefix lacks the expected SHA.

A packaged-service smoke test scanned the public DevGuard AI repository through the cloud proxy without a GitHub token. It pinned `818495b122a199bc473210de461efc09aa7fc000` and reported a complete tree with 53 entries, 37 GitHub requests, and 34 blob reads totaling 112,629 bytes. GET results reported one README, five recognized test paths, and 34 files inspected for secret signatures. The scan was partial because the dependency check was skipped.

# Stage 3 Build, Part 3

December 10, 2026 · Codex, based on GPT-6 per the session identity

Verified merged main `612d67440d671acfe38b51c6e6b858edbddf7ad2`, read the repository guidance and current requirements, architecture, API, database and scoring policy, then worked on `build/dependency-scoring`. Used cloud shell and Git tools, Maven Wrapper on Temurin 17, PostgreSQL in a disposable Docker container, JUnit, mocked HTTP servers and a direct HTTPS connectivity probe.

- Added static parsing of installed exact npm versions from package-lock v2/v3 and literal project-level Maven declarations. The XML parser disables DOCTYPE, external entities, external DTD and schema access, and XInclude. It does not execute referenced files or build tools.
- Collected bounded, deduplicated and sorted coordinates for at most five OSV batches of 100. Reused the bounded HTTP subscriber, applied the shared scan deadline, validated response cardinality and advisory IDs, and kept confirmed findings when some coverage was incomplete. Advisory evidence stores typed coordinates, a validated ID, an optional modification time, and a sanitized representative path.
- Applied the published v1 weights without changes and persisted the score and its breakdown in the same transaction as terminal findings. The ruleset version advanced to 2. Completed checks define the evaluated weight, and partial scans carry a provisional score only when at least one check completed.

`./mvnw clean verify` succeeded with **58 tests passed, 0 failures, 0 errors, and 0 skips**, including PostgreSQL 17.12 integration. Tests exercised parser scope, hostile XML, OSV ordering and limits, malformed and paginated results, timeouts, scoring and rollback. The PostgreSQL test verified a synthetic credential was absent from API output, persisted scan/check/finding data and captured logs. During development the new fixture exposed a score expectation that counted a credential appearing at two distinct locations as one. The fixture expectation now follows the published cap, and its rollback case forces an actual database write failure.

A read-only OSV `POST https://api.osv.dev/v1/querybatch` for one public coordinate failed at the cloud HTTPS proxy with CONNECT 403 (curl HTTP status `000`). No live OSV response was obtained. HTTP fixtures verified the request/response handling, and runtime failures are represented as incomplete dependency checks. Managed, inherited, interpolated and snapshot Maven versions, unsupported npm entries or ecosystems, and OSV pages beyond the first remain outside coverage. Frontend, history, export and deployment remain outside Part 3.

# Stage 3 Build, Part 4

December 10, 2026 · Codex, based on GPT-6 per the session identity

Verified merged main `efa6a4deeb34f4b9812d4d96481cf62070fe3389`, inspected repo guidance, specifications and tests, and branched as `build/backend-history-export`. Used Git and shell tooling, Maven Wrapper, Java 17, PostgreSQL in a disposable Docker container, MockMvc, and local HTTP requests to the packaged backend.

- Added public-verified terminal history with normalized repository input, limits from 1 to 20 (default 10), a seven-day cutoff, and descending finish time and UUID ordering. Per-repository pruning and bounded scheduled cleanup enforce the terminal retention cap without removing active scans. Flyway V3 adds the retention index.
- Added a JSON attachment that uses the same sanitized DTO and active/expired handling as the results endpoint. The attachment filename is derived from the validated scan UUID. Added database readiness with a generic response and connection validation within the existing pool budget.
- Added local smoke instructions and a Java 17 GitHub Actions Maven verify job with a PostgreSQL 17 service and read-only repository permissions. Verified the exact checkout and setup-java pins against upstream tag refs, and parsed the workflow YAML and checked its configuration locally. Hosted workflow execution is tracked on the PR.

Java 17 Maven Wrapper `clean verify` on PostgreSQL 17.12 succeeded with **71 tests passed, 0 failures, 0 errors, and 0 skips**. The suite verified ordering and limits, public filtering, expiry and cleanup, export DTO parity and synthetic secret exclusion, invalid requests and active exports, and the readiness success and failure responses. The packaged backend returned ready and public-only history against the same disposable PostgreSQL test data. Its JSON attachment matched the results response byte for byte and omitted the synthetic credential.

The seven-day cutoff applies at read time. Physical retention cleanup also runs in batches, so cleanup retries can lag after a storage failure. Readiness tests database connectivity only. Live OSV connectivity was outside this part's verification.

# Stage 3 Build, Part 5

December 10, 2026 · Codex, based on GPT-6 per the session identity

Verified merged main `f766bd2e7d1c52cf8a5d8129500cafce7f04d0fb`, read the repository guidance and design documents, and inspected the Spring Boot status, scope, findings, scoring and history DTOs. Used the cloud shell, Git, npm, Vitest, ESLint, TypeScript, Next.js, Chromium with Playwright, and a disposable local Spring Boot and PostgreSQL instance.

- Built a responsive single-page frontend at `frontend/` with a public repository form, a check overview, dark and light themes, and keyboard navigation. The typed API client applies request timeouts. Polling checks active scans every two seconds, respects `Retry-After`, and stops on terminal status or deadline.
- Added a results dashboard with pinned commit links, severity groups and evidence, check outcomes and scope, and the backend's score and deduction details. Added repository-scoped history with prior report navigation and a JSON attachment fetched from the existing export endpoint. The build uses static export and `NEXT_PUBLIC_API_BASE_URL`. No backend contract changes were needed.
- Verified that test fixture identifiers were absent from the static output. Captured desktop landing, mobile landing and fixture-results screenshots under `/workspace/devguard-frontend-artifacts`. The report screenshot uses controlled test data.

| Verification | Observed result |
| --- | --- |
| `npm run lint -- --max-warnings 0` | Passed with zero errors and warnings. |
| `npm run typecheck` | Passed with zero TypeScript errors. |
| `npm test` | 3 Vitest files, 29 tests passed, zero failures or skips. |
| `npm run build` | Next.js 16.5.1 compiled, type-checked and exported the static landing route and built-in not-found route to `out/`. |
| Chromium 156 fixture smoke | Passed keyboard submission, desktop and mobile layout, theme toggle, two active status polls, provisional report rendering, history, 409 recovery, 429 cooldown messaging, and export comparison. |
| Chromium 156 with real local API | Scanned the public DevGuard AI repository and pinned the expected merged SHA. The backend returned `partial` with `LIMIT_REACHED`, including a file-read cap and unresolved Maven entries. The browser loaded the report and history, and the JSON download matched the results endpoint. |

The frontend requires the public API base at build time and an approved origin in backend CORS settings. The live test used the local backend and cloud GitHub access. Hosting configuration and broader browser coverage were outside this verification.

# Codex evidence for Stage 4

December 10, 2026 · Codex, based on GPT-6 per the session identity

Verified main at `38e19274aa1258e75232575779a626384878ea8e`, read the project guidance and relevant design files, inspected the backend and frontend sources and tests, and created `test/stage-4-verification`. Matched each Stage 1 acceptance criterion to existing tests and new browser coverage in [the test report](../docs/test-report.md).

## Work and tools used

- Used Git, GitHub CLI and shell tools to audit the checkout and verify action commit pins against upstream refs.
- Used the Maven Wrapper, Temurin 17 and a disposable PostgreSQL 17.12 Docker instance to run backend tests. Added tests for occupied worker capacity, release after failure and idempotent reaping of abandoned scans. Confirmed that the test launcher is absent from the packaged backend JAR.
- Used Node.js 24.22.3, npm, ESLint, TypeScript, Vitest, Next.js and Playwright. The browser suite drives the production static frontend against real Spring Boot and a separate PostgreSQL database. It substitutes GitHub and OSV through loopback HTTP fixtures and advances admission windows without changing the scan deadline.
- Added SHA-pinned frontend CI with exact Node setup, npm lockfile installation, lint, type check, Vitest, production build and Chromium end-to-end coverage.

## Commands and observed results

| Command | Result |
| --- | --- |
| `./mvnw clean verify` with `DEVGUARD_POSTGRES_TEST=true` | 73 passed, 0 failures, 0 errors, 0 skips. |
| `npm ci` | Completed successfully using the lockfile. |
| `npm run lint -- --max-warnings 0` | Passed with zero warnings. |
| `npm run typecheck` | Passed. |
| `npm test` | 29 passed, 0 failed, 0 skipped, across three files. |
| `npm run build` | Next.js generated the production static export. |
| `npm run test:e2e` with Chromium 156 | 5 passed, 0 failed, 0 skipped, across real-app browser cases. |

Two preliminary browser runs each passed four cases and failed the invalid/private case on ambiguous locators. Scoped the validation alert and rejection assertions and removed the repeated global reason from each skipped row. The final run covered private and missing repository handling, both OSV failure modes, keyboard and mobile interaction, history and export parity, redaction, and the absent execution marker.

## Hosted CI

Hosted check results are linked from the pull request. Local and hosted results are tracked independently.

## Remaining validation

Deployed provider access and quotas, the separate live release scans and timing sample, and broader browser and assistive-technology coverage remain open.

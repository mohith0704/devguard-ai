# Stage 6 Codex evidence

## Scope and activities

Codex fetched `origin/main` and branched from `f484a2426a97a5fdba742a56d45b8ed4f8d94192`. It cross-checked the setup instructions, endpoints, report interpretation and release gates against the backend and frontend source, configuration, workflows, tests, design documents, Stage 4 test report and Stage 5 review. It used shell and file-editing tools, Git, GitHub CLI, Docker, curl, Python, Maven Wrapper, npm and Playwright. The task did not expose a model identifier.

The Stage 3 Chromium captures were available from local artifacts. Codex verified the copied PNGs byte-for-byte against the original files and labeled the report screenshot as fixture data. [Stage 3 evidence](03-build.md)

## Observed verification

| Check | Result |
| --- | --- |
| Clean clone and frontend environment example | Public HTTPS clone resolved to the expected commit. The example copied successfully to an ignored `.env.local` in the clone. |
| Backend | Java 17, Maven Wrapper `clean verify` and disposable PostgreSQL 17 with integration tests enabled. 74 passed, 0 failures, 0 errors, 0 skipped. |
| Frontend | Node 24.22.3, `npm ci`, lint with zero warnings allowed, typecheck and static production build succeeded. Vitest reported 29 passed. |
| Browser integration | Playwright with system Chromium, actual Spring Boot and PostgreSQL, static frontend, and deterministic GitHub/OSV fixtures. An initial startup stopped before running tests because the development frontend was still on port 3000. The isolated rerun reported 5 passed out of 5. |
| Local startup and API | PostgreSQL accepted connections, Spring Boot applied Flyway migrations, readiness returned HTTP 200. Next.js served the landing page, and the packaged JAR also reached readiness. A live scan of the public project resolved the expected SHA and returned `partial` with `LIMIT_REACHED`. History included that scan, and the JSON export matched the results response byte-for-byte. |
| Live provider probes from the cloud workspace | GitHub rate-limit and project metadata endpoints both returned HTTP 200. The OSV querybatch request stopped at proxy CONNECT HTTP 403 before reaching OSV. |
| GitHub CI on the merged base | Backend and frontend workflows both concluded successfully. [Backend](https://github.com/mohith0704/devguard-ai/actions/runs/48512397819) · [Frontend](https://github.com/mohith0704/devguard-ai/actions/runs/48512397870) |
| Documentation | Checked 38 relative links, including four explicit anchors, and confirmed the three GitHub links through GitHub CLI. Validated eight shell blocks with `sh -n` and checked the diff for whitespace errors. |

The local run verifies the documented application workflow. Managed PostgreSQL TLS, ingress behavior, hosted restart recovery and provider access from the eventual hosting environment remain release gates. The demo script and verified local screenshots are available. The final recording and hosted scan evidence are pending. [Release checklist](../docs/release-checklist.md)

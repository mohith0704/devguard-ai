# Stage 7 ship evidence

## Scope

Codex fetched `origin/main` at `86ea392ebfda5adb602a43b162ab3a4db8099dc5` and created `deploy/stage-7-preparation`. It read the deployment guide, checklist, Spring Boot and Next.js configuration, Maven Wrapper, and CI workflows. It used Cloud Runtime guidance, shell and file-editing tools, Git, GitHub CLI, Docker, OpenSSL, curl, Maven Wrapper, npm and Playwright. A model identifier was unavailable.

The checked-in changes prepare one Render Docker instance, a separate managed PostgreSQL database, and a Vercel static build. Java 17 base images are pinned by digest. The documented production JDBC URL requires certificate and hostname verification. Database connection and statement limits and Flyway migration files retain their existing settings. The Vercel configuration consumes only the public API base. Render requests private settings at setup.

## Observed checks

| Check | Result |
| --- | --- |
| Backend | Java 17 and Maven Wrapper `clean verify` with PostgreSQL 17 integration tests enabled. 74 passed, 0 failures, 0 errors, 0 skipped. |
| Frontend | Node 24.22.3, `npm ci`, lint with zero warnings allowed, typecheck and static production build succeeded. Vitest reported 29 passed. A retry used a writable npm cache after the default cache path failed. |
| End-to-end | 5 Playwright tests passed using Chromium, the real application and PostgreSQL, and deterministic provider fixtures. |
| Frontend bundle | Built again with a synthetic production API origin and dummy backend token/password canaries. The configured API origin appeared in the output. Neither canary appeared. |
| Docker image | Built from the pinned Java 17 stages. A plain build could not fetch Maven through the Cloud TLS proxy. A temporary Dockerfile added build-only CA and Maven settings secret mounts, and a build-time host mapping resolved the managed proxy name. TLS verification stayed enabled. The runtime stage was identical to the checked-in Dockerfile. |
| Runtime and TLS | Verified Java 17, UID 10001, and no Maven or Java compiler. The container started with a read-only root, writable temporary directory, all Linux capabilities dropped and `PORT=10000`. PostgreSQL reported five TLS sessions, Flyway applied V1–V3, and the readiness endpoint returned HTTP 200 before and after restart. A DNS alias absent from the certificate was rejected by the JDBC hostname verifier. |
| CORS | The exact configured test origin received `Access-Control-Allow-Origin`. An unrelated test origin did not. |
| Staged diff | No generated database password, recognizable GitHub token, or private-key literal was found. Deployment-guide shell examples passed syntax checks and referenced local files were present. |
| Deployment configuration | Parsed the Blueprint YAML and Vercel JSON and verified the requested paths, readiness route and environment keys against repository configuration. Hosted provider validation is pending. |

## Account-side release gates

Apply the Blueprint and create or select persistent managed PostgreSQL. Upload the provider's CA, configure the JDBC URL and credentials in Render, create the Vercel project and set its production API URL, then validate the exact frontend CORS origin. Confirm hosted readiness, Flyway, TLS, restart recovery, GitHub/OSV egress, and a real browser scan before release. No provider resources were created and no hosted URLs were issued. [Deployment guide](../docs/deployment-guide.md) · [Release checklist](../docs/release-checklist.md)

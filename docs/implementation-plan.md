# Implementation and verification plan

December 24, 2026 is the delivery target. Implement only the requirements covered by the Stage 2 design. Later work uses Java 17, Maven Wrapper, a supported Next.js LTS-compatible Node toolchain pinned in the project, and PostgreSQL. Keep one Spring service and one static frontend. Use PostgreSQL for durable data and an in-process executor for bounded scan work.

| Dates | Milestone | Exit evidence |
| --- | --- | --- |
| Dec 10 | Plan and review | Check documents against merged Stage 1 and record unresolved provider assumptions. |
| Dec 11–13 | Project skeleton, migrations, API lifecycle and SHA-pinned ingestion | PostgreSQL lifecycle smoke test and controlled GitHub fixture pass. Confirm deployment account access and network prereqs in parallel. |
| Dec 14–17 | Static checks, npm/Maven adapters, OSV, scoring and redaction | Controlled provider fixtures prove match handling, incomplete outcomes, caps and scoring. |
| Dec 18–21 | Dashboard, history, export, accessibility and CI | Playwright completes the scan-to-export flow. History and export match persisted results. |
| Dec 22–24 | Deployment, live smoke and demo | Record hosted health and quota checks, compare safe live evidence to pinned commits, and run the Stage 1 timed smoke sample. Keep the final day available for fixes. |

## Test plan

| Layer | Planned checks |
| --- | --- |
| JUnit unit | Repository identifier and URL normalization, public visibility gate, SHA pinning, budget boundary arithmetic and deadline behavior with a controllable clock. Cover deterministic rule order, XML/YAML limits, npm v2/v3 exact tuples, Maven unresolved declarations, OSV batch mapping and incomplete outcomes. Test scoring caps and provisional rounding, redaction of a synthetic sentinel and safe link construction. |
| Spring integration with PostgreSQL and controlled HTTP servers | Run Flyway against PostgreSQL in GitHub Actions. Check activation and terminal transitions, repeated finalization, lease expiry after simulated restart, pruning, history order, status and export equivalence, rate limits and unavailable persistence. Assert exact provider requests and simulate 403/429, redirects, truncated trees, oversized streams, fewer OSV results and timeouts. Assert raw fixture content and credential sentinel are absent from database rows, logs and returned payloads. |
| Vitest | Validate DTO handling, status polling and terminal stop, provisional score presentation, severity labels, retry messaging and JSON download behavior. |
| Playwright | Use the real frontend and backend with controlled provider responses. Submit, poll, inspect evidence, revisit history and export. Exercise an incomplete scan, a rejected repo and keyboard navigation. |
| Live smoke | After deployment, scan three small public repositories and confirm commit and evidence against GitHub. Run the Stage 1 10-run sample under normal upstream conditions. Keep live checks outside required deterministic CI. Record command, environment and observed outcomes. |

## Deployment assumptions and checks

Candidate target is Vercel static hosting for the frontend and one Render Java service with managed PostgreSQL. Plan to package a Java 17 image with Maven wrapper-based build and run it as one backend replica. Bind to the provided port, run migrations, and expose a readiness endpoint that checks DB connectivity. Use same-region DB connectivity and secrets for the connection string and GitHub credential. Expose only the API origin to the frontend. Record observed plan and quotas before relying on any tier.

| Assumption | Stage 2 observation and release gate |
| --- | --- |
| GitHub REST access and usable quota | Cloud GET to `api.github.com/rate_limit` returned HTTP 200. That does not establish deployed service identity or quota. From the deployed backend verify repository metadata, SHA-pinned tree/blob requests and remaining quota under the selected credential. |
| OSV reachability | Cloud outbound CONNECT to `api.osv.dev` returned 403. Request an approved cloud egress rule if needed for live cloud validation. From the target backend run a controlled exact-coordinate batch lookup and verify that the response matches the parser contract. |
| Hosting and billing | Cloud requests to the official Render free-tier and Vercel Hobby documentation pages were blocked with CONNECT 403. Current plan eligibility, cold-start behavior, build/runtime limits, PostgreSQL lifetime and storage, account permissions, outbound access and any cost are unverified. Validate them in provider settings before deployment. |
| Java 17 | Cloud reports Java 21. Build and test with Java 17 in CI and in the backend image. |
| Network and operations | Verify the two-worker behavior, forwarding header trust and CORS against deployed origins. Check browser submit/poll/export and confirm the backend survives a restart with scan history intact and abandoned scans expiring. |

If hosted accounts or quotas block deployment, deliver the full local demo using PostgreSQL and controlled provider fixtures and record the missing hosted validation. If OSV is unreachable, demo its partial outcome live and use a fixture for the advisory match. Keep the Stage 1 success criteria open wherever live behavior has not been demonstrated. Keep application features independent of paid AI APIs.

## Stage 1 decisions

- Dependency scope is npm package-lock v2/v3 and exact project-level Maven versions. An incomplete parse or lookup remains visible in scope.
- Policy v1 fixes weights and severities. Only complete scans with matching policy and ruleset versions are compared.
- Anonymous history is shared for verified public repositories, with seven-day retention and a 20-record cap. Initial service and client limits are in the architecture and will be checked against real provider quotas.
- GitHub auth uses a server-side credential scoped to public reads when configured. Account access, real quotas, approved OSV connectivity and paid versus free hosting remain deployment decisions pending validation. Avoid relying on the cloud Git proxy for application API credentials.

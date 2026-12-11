# Release checklist

Checked items identify evidence already observed. Open items are release gates for the target host.

## Repository and scope

- [x] Confirm [mohith0704/devguard-ai](https://github.com/mohith0704/devguard-ai) is public.
- [x] Document implemented features, API behavior, setup and constraints. [README](../README.md) · [API contract](api-contract.md)
- [x] Review hosted configuration requirements and local security and reliability findings. [Code review](code-review.md)
- [ ] Confirm the final submission revision and the challenge’s required links and demo format.

## Tests and security

- [x] Run the backend suite with disposable PostgreSQL, frontend lint, type checks and Vitest, and the static build. Verify the full browser flow with deterministic providers. [Verification evidence](../codex-evidence/06-document.md)
- [x] Exercise public visibility checks, SHA pinning, request and byte limits, deadline recovery, and incomplete coverage. [Test report](test-report.md)
- [x] Verify synthetic credential redaction, matching results and export, and the imported-code execution marker check. [Test report](test-report.md)
- [x] Add automated checks for Render and Vercel configuration and exercise the read-only smoke probe with local fixtures. [Release workflow](../.github/workflows/release-checks.yml)
- [ ] Confirm Backend CI, Frontend CI and Release checks conclusions on the final release revision.
- [ ] Verify host-side request limits and public-read GitHub credential scope if using a token. Confirm production secrets are excluded from client configuration and logs.

## Hosting and live providers
- [x] Prepare the Java 17 runtime image, Render Blueprint and Vercel static configuration. [Stage 7 evidence](../codex-evidence/07-ship.md)

- [x] Record the deployed [Render API](https://devguard-ai-ala7.onrender.com) and [Vercel frontend](https://devguard-ai-frontend.vercel.app). [Deployment guide](deployment-guide.md)
- [ ] Run the on-demand production smoke workflow on `main` after merge. The Stage 8 workspace proxy blocked access to both hosts.
- [ ] Verify the hosted Java 17 runtime, database TLS, backups, and restore procedure.
- [ ] Apply Flyway migrations and verify readiness, restart recovery, and report persistence on the target host.
- [ ] Verify the production API base in the deployed frontend and the exact CORS allowlist. The production smoke workflow checks allowed and unrelated origins.
- [ ] Verify GitHub REST and OSV querybatch egress with the target runtime. Record auth and quota behavior. The cloud review reached GitHub and encountered proxy CONNECT 403 for OSV. [Deployment guide](deployment-guide.md)
- [ ] Verify three small live public repository scans and inspect their commit and evidence against GitHub. Run the separate ten-scan timing sample from [Stage 1](requirements.md#proposed-release-success-criteria).

## Demo evidence

- [x] Provide verified [desktop](images/landing.png), [mobile](images/landing-mobile.png) and [fixture report](images/report-fixture.png) screenshots.
- [x] Provide a [four-minute demo script](demo-script.md) with a live workflow and explicit fallback evidence.
- [x] Document the small-repository demo and the observed partial scan of DevGuard AI. [Demo scenarios](demo-script.md#reproducible-scenarios)
- [ ] Rehearse and capture the final submission recording. Label any fixture or previously recorded results, and present only observed findings and scan states.

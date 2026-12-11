# Stage 8 — Automate: Codex evidence

**Project:** DevGuard AI — GitHub Repository Security & Health Analyzer  
**Date:** December 11, 2026  
**Stage:** 8 of 8 — Automate  
**Implementation:** [PR #14](https://github.com/mohith0704/devguard-ai/pull/14), merged into `main` as `163c1098e962b8358a4d2def38c4a7c77ce90942`

## Goal

Make the Render/Vercel release repeatable and verifiable without putting deployment credentials in GitHub Actions. Preserve existing backend and frontend CI tests, then add read-only production smoke checks.

## Codex capabilities and model evidence

Codex was used to inspect the repository's deployment configuration and CI, modify code and documentation, add Python release verification and tests, and prepare a pull request. The work used repository/file editing, shell commands, local tests, Git and GitHub pull-request workflow. **The exact model identifier for this Stage 8 Codex session was not independently recorded here and should be confirmed from the original Codex session.** Do not infer it from other stages.

## Files and automation added

- [`.github/workflows/release-checks.yml`](../.github/workflows/release-checks.yml) — validates deployment configuration on pull requests and pushes to `main`; offers a manually triggered `production-smoke` job only on `main`.
- [`scripts/release_smoke.py`](../scripts/release_smoke.py) — validates checked-in Render and Vercel settings, then uses GET and OPTIONS requests to check API readiness, frontend response and exact-origin CORS behavior. It does not submit repository scans or access production credentials.
- [`scripts/test_release_smoke.py`](../scripts/test_release_smoke.py) — controlled HTTP fixtures for healthy/unhealthy readiness, allowed and rejected CORS, and configuration constraints.
- Updated [README](../README.md), [deployment guide](../docs/deployment-guide.md), [release checklist](../docs/release-checklist.md) and [demo script](../docs/demo-script.md) with hosted URLs, workflow instructions, limits and repeatable demo scenarios.

## Verification and observed results

| Check | Evidence / observed result |
| --- | --- |
| Stage 8 local smoke tests | 6 Python release-check tests passed, as reported in the PR preparation. |
| Backend application | 92 backend tests passed locally with PostgreSQL integration enabled, as reported in the PR preparation. |
| Frontend application | 30 Vitest and 5 Playwright tests passed; lint, typechecking and production build passed locally, as reported in the PR preparation. |
| Pull request | [PR #14](https://github.com/mohith0704/devguard-ai/pull/14) merged into `main` after Backend CI, Frontend CI and Release checks passed. The first Backend/Frontend CI run encountered an external Maven-distribution download failure; the reruns passed. |
| Production smoke | [GitHub Actions run #48760811716](https://github.com/mohith0704/devguard-ai/actions/runs/48760811716) passed on retry. The initial run timed out reaching Render readiness (curl exit 28); subsequent `configuration` and `production-smoke` jobs both passed. |
| Real application scanning | On Dec 11, a live scan of `octocat/Hello-World` completed with 90/100, detecting missing recognized test paths. A live scan of `mohith0704/ShopLedger` at commit `dcaa6aaa5a3ba611e42da455cb1ad84b84cefe0f` completed with 100/100, 68 dependency versions evaluated and no scope omissions. These scans were performed separately from the smoke workflow. |

## Security and limitations

- Production smoke performs **read-only** HTTP checks. It does not validate GitHub or OSV network access, scan writes, persistence of new reports or all security-rule outcomes.
- The GitHub API access token and database credentials are configured server-side, not committed to the source repository or provided to the browser.
- Render cold starts can exceed a single short readiness probe; the initial manual workflow attempt timed out and the retry succeeded. A successful retry should not be represented as proof that startup latency is solved.
- Some large repositories return **Partial** results because of the bounded 50-file inspection cap or unsupported inherited Maven metadata. Provisional scores explain evaluated weight and do not certify security.
- The Stage 8 workspace could not directly probe the hosted origins because its proxy blocked requests; the later GitHub Actions production-smoke run supplied independent deployment evidence.

## Submission pointers

- [Live application](https://devguard-ai-frontend.vercel.app)
- [Public source repository](https://github.com/mohith0704/devguard-ai)
- [Eight-stage evidence folder](https://github.com/mohith0704/devguard-ai/tree/main/codex-evidence)
- [Automated release workflow](https://github.com/mohith0704/devguard-ai/actions/workflows/release-checks.yml)

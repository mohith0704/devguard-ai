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

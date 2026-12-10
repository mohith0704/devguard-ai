# DevGuard AI requirements

Stage 1 · Understand · December 10, 2026  
GeeksforGeeks × OpenAI Build with Codex One-Month Challenge  
Repository `mohith0704/devguard-ai` · Target branch `main` · Target delivery December 24, 2026

## Problem and users

Maintainers and reviewers of public GitHub projects need a quick, repeatable way to identify actionable security and maintenance gaps before deciding where to investigate. Relevant evidence is scattered across dependency files, source configuration, documentation and test directories. DevGuard AI brings that evidence into one report and explains how it affects a repository health score.

- **Primary users** are open-source maintainers and contributors who want to prioritize fixes and track changes across scans.
- **Secondary users** are reviewers, students and small engineering teams assessing unfamiliar repositories. They need evidence they can verify at the scanned revision.

## Essential MVP

| ID | Requirement |
| --- | --- |
| F1 | Accept a public GitHub repository URL or owner/repository identifier. Resolve the default branch to a commit SHA and pin all file reads to it. Return clear errors for invalid input, inaccessible repositories and provider failures. Reject non-GitHub URLs and private repositories. |
| F2 | Analyze repository data through GitHub REST using bounded reads. Apply a small deterministic rule set for security and quality signals, including likely committed credentials and one GitHub Actions configuration hygiene rule for unpinned third-party actions. Redact suspected secrets before storage, logging or display. |
| F3 | Read supported npm lockfiles and Maven POM declarations. Query OSV for exact versions. Report unsupported formats, unresolvable declarations and lookup failures as incomplete checks. Include the package, version, advisory ID and evidence path for each match. |
| F4 | Check for common README and test file or directory conventions. Report the observed paths and distinguish absence in the inspected scope from a check that could not complete. Do not infer test execution, quality or coverage from file presence. |
| F5 | Show a findings dashboard with severity, rule, evidence, commit, check status and scope. Explain a deterministic 0–100 score using published weights, deductions and a versioned scoring policy. Mark partial scores provisional and show which checks were omitted. Withhold the score if no check completed. |
| F6 | Persist terminal scan summaries and redacted findings in PostgreSQL. Show recent scans for the same repository, including commit, time and outcome. Export the displayed results as JSON with the same evidence, scope and redaction as the dashboard. |

Checks have explicit outcomes for completed, partial, skipped and failed. A completed check with zero findings means that its rules found no matches in the inspected data. Unsupported input and unavailable upstream data have their own outcomes.

### Future scope

Additional ecosystems and transitive dependency resolution beyond supported lockfile data, custom rules, private repositories, authenticated workspaces, scheduled scans, pull-request checks, notifications, richer trend views, PDF export and optional AI summaries. Any private-repository workflow would require a separate authorization and data-handling design.

## Non-functional requirements

- **Safe ingestion.** Treat repository contents as untrusted data. Never execute imported code, tests, workflows, scripts or package hooks. Use approved GitHub API requests and OSV queries. Do not follow repository-supplied external URLs.
- **Bounded work.** Proposed initial caps per scan are 60 seconds end to end, 5,000 tree entries inspected, 50 file reads, 256 KiB per file, 2 MiB aggregate file content, 60 GitHub requests and 500 exact package versions across at most 5 OSV requests. Enforce caps and show what was skipped. Respect provider rate limits and bound retries within the original scan deadline.
- **Secret handling.** Use rule ID and path or line location as credential evidence. Exclude matched values from stored data, responses, exports and logs. Retain only structured findings and scan metadata. Keep provider credentials server-side.
- **Reproducibility.** Record the commit, scan timestamp and ruleset version with the observed OSV results. Equal findings and check outcomes yield equal scores under the same scoring policy. Advisory data can change between scans of the same commit.
- **Cost and access.** Core checks, scoring and reports require no paid AI API. Validate hosting quotas and approved egress separately. Dashboard status and severity must be readable without relying on color.
- **Reliability.** Return a terminal status within the configured deadline, including on upstream errors. Avoid presenting partial runs as clean. History should contain one terminal record per scan ID, including after repeated result writes.

## User stories and acceptance criteria

| Story | Acceptance criteria |
| --- | --- |
| As a maintainer, I want to scan a public repo so I can review the current revision. | A supported URL produces a scan ID and all reads reference the resolved SHA. Invalid, private or inaccessible input creates no content-analysis work. A repository or response above a cap is stopped or marked partial with the specific cap shown. |
| As a maintainer, I want to locate security findings without leaking credentials. | A fixture with a fake credential sentinel produces the expected rule and path. The value is absent from the API response, dashboard, logs, stored result and export. A fixture with an unpinned third-party action reference reports its workflow path. |
| As a reviewer, I want to verify dependency advisories. | A fixture with known package versions and controlled OSV responses yields the expected package/version/advisory tuples. Timeout or unsupported version declarations produce incomplete status instead of zero vulnerabilities. |
| As a contributor, I want to see what documentation and tests exist. | Fixtures with and without recognized README and test paths produce the expected observations. An incomplete tree does not support a claim that files are absent. No coverage percentage appears. |
| As a reviewer, I want to understand and reproduce the health score. | Given identical findings and check outcomes under the same policy version, the score and deduction breakdown match across runs. Partial results are visibly provisional. A scan with no completed checks has no score. |
| As a maintainer, I want to revisit and share scan results. | Two scans of a repository appear with distinct IDs, commit metadata, timestamps and outcome. Downloaded JSON contains the corresponding dashboard findings, check outcomes and scope metadata and applies the same redaction. |

## Risks and limitations

| Risk | Mitigation or limitation |
| --- | --- |
| GitHub truncation, request quotas and OSV outages | Pin the SHA, enforce request budgets, respect rate-limit responses and show partial status. Test outages with controlled responses. |
| Dependency parsing gaps | Support npm lockfiles and exact Maven POM declarations first. Identify unresolved Maven properties, imported BOMs, inherited dependencies and unsupported formats as out of scope for resolution. |
| Untrusted input and data leakage | Restrict destinations, bound reads and parsing, disable external XML entities and external resolution, and verify redaction across storage and outputs using fake credentials. |
| False positives and false negatives | Describe credential and configuration findings as rule matches and provide evidence. File presence alone does not establish test quality or coverage. |
| Score misinterpretation | Publish weights, show deductions and scope, and label partial results. The score measures the selected checks and cannot certify repository security. |
| Public endpoint abuse or hosting limits | Set input limits, concurrency and rate limits before a public demo. Validate service timeouts, backend connectivity, database availability and provider quotas early. |

## Feasibility and delivery

December 10–24 provides 15 calendar days inclusive. The scoped MVP is feasible if repository ingestion, provider access and deployment prerequisites are validated early. The main schedule risks are upstream quotas, dependency parsing and deployment. This is a planning estimate based on a README-only checkout.

| Dates | Planned milestone |
| --- | --- |
| Dec 10 | Requirements and validation plan |
| Dec 11–13 | GitHub ingestion, URL validation, SHA pinning and scan budgets |
| Dec 14–17 | Deterministic checks, redaction, dependency parsing, OSV and scoring |
| Dec 18–21 | Dashboard, PostgreSQL history, JSON export and integration checks |
| Dec 22–24 | End-to-end checks, deployment validation, fixes and demo preparation |

Proposed stack is Next.js, TypeScript and Tailwind CSS for the frontend, Java 17 and Spring Boot for the backend, PostgreSQL for history, GitHub REST and OSV for data, JUnit and Vitest for focused checks, Playwright for the demo flow and GitHub Actions for CI. Vercel and Render are deployment candidates. Toolchain provisioning, service credentials and hosting feasibility are later-stage work.

## Proposed release success criteria

- Pass every story above with deterministic fixtures and controlled upstream responses in CI. Include explicit cases for rejected input, timeouts, budget limits and incomplete scans.
- Scan three small public repositories live and verify the reported commit and evidence against GitHub. Demonstrate at least one OSV match using a deterministic fixture, independent of live advisory changes.
- For a 10-run smoke sample of supported small repos under normal upstream conditions, finish at least 9 within 30 seconds and all within the 60-second deadline. In forced quota and timeout cases, terminate within the deadline with truthful partial or failed status.
- Confirm zero occurrences of the synthetic credential sentinel in persisted records, logs, API responses, dashboard output and exported JSON. Verify imported repository code is never invoked.
- Complete the submit, inspect findings, revisit history and export flow in Playwright with no paid AI service configured.

## Open decisions

- Confirm npm lockfiles and exact Maven declarations as the initial dependency scope.
- Choose scoring weights, finding severity mappings and rules for comparing complete versus partial scans.
- Confirm public demo rate limits, scan-history retention and whether anonymous users share repository history or need session isolation.
- Confirm deployment quotas, GitHub authentication approach and OSV egress from the target backend.

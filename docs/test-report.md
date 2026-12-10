# Stage 4 test report

December 10, 2026 · Stage 1 baseline requirements · Main revision reviewed `38e19274aa1258e75232575779a626384878ea8e`

## Acceptance criteria

| Stage 1 story | Existing coverage reviewed | Stage 4 coverage and evidence |
| --- | --- | --- |
| Scan a supported public repository, pin all reads, reject invalid or inaccessible input, and stop at caps | `RepositorySlugTest`, `GithubClientTest`, `RepositoryIngestionTest`, `ScanBudgetTest`, Vitest API client and polling tests | The browser submits a public repository with the keyboard. The provider request audit checks the branch lookup, pinned tree and every blob SHA. Invalid input causes no provider request. Private and missing repositories cause metadata requests only. Backend boundary tests cover tree entries and bytes, file size, aggregate bytes, GitHub requests, blob attempts and finding limits. |
| Find suspected credentials and unpinned Actions with safe evidence | `RepositoryIngestionTest`, PostgreSQL lifecycle tests, Vitest report rendering | The browser displays the sanitized credential location and the pinned evidence link. The results response, browser and downloaded export omit the synthetic credential. PostgreSQL integration checks the stored scan, checks, findings and captured logs. An unpinned action produces a finding with its workflow path. |
| Match exact dependencies and show incomplete coverage for unsupported or unavailable data | `DependencyManifestsTest`, `OsvClientTest`, `RepositoryIngestionTest` | OSV receives only the expected package tuple and returns the exact expected package, version and advisory evidence. HTTP 503 and a delayed OSV response each produce a partial scan and a failed dependency check. Unsupported npm and Maven declarations and OSV limits remain covered by backend tests. |
| Distinguish README and test presence, absence and incomplete inventory | `RepositoryIngestionTest`, Vitest report rendering | The browser flow checks recognized README and test paths, absence findings on complete empty inventory, and no absence findings on truncated inventory. The dashboard has no test coverage claim. |
| Reproduce versioned health scoring and explain provisional or unavailable scores | `HealthScoringTest`, PostgreSQL score persistence, Vitest report rendering | Two scans with identical fixtures return equal deductions and scores under the same policy. The mobile flows display provisional results and exclude the failed check from evaluated weight. A scan with no completed check has no score or score breakdown. |
| Reopen history and export the same redacted results | PostgreSQL history, retention and export tests, Vitest client tests | Two distinct IDs appear in history with commit, finish time and outcome. Selecting the earlier row requests that scan’s report. The browser download is byte-for-byte equal to the results response. Backend integration continues to verify active export rejection and aged record expiry. |

## Safety and reliability

- Playwright serves the production static build and launches real Spring Boot and PostgreSQL. Only GitHub and OSV are replaced by loopback HTTP fixtures. The test-only launcher advances the admission clock between cases while keeping the real scan deadline and application worker and storage paths.
- The fixture supplies a shell script, an npm lifecycle hook and an Actions run step that would create a harmless marker if executed. The end-to-end test verifies the marker stays absent and audits provider requests, including the absence of requests to a repository-supplied resource URL. Source inspection also found no repository execution path in application code.
- The added concurrency test occupies two real executor workers, rejects a third reservation without queueing or persisting it, and checks that a failing worker releases capacity. The added PostgreSQL recovery test expires abandoned accepted and running rows, then reruns recovery and checks that the state and skipped outcomes stay intact.
- The browser tests check a 60-second accepted-to-deadline interval and verify fixture completion before that deadline, including the forced OSV timeout. The budget unit tests exercise the five-second per-request cap and the reserved publication window without a wall-clock wait.
- Mobile Chromium exercises the partial-report layout at 390 px. The keyboard flow follows the skip link, tabs to the repository field, and submits with Enter. A full assistive-technology and cross-browser audit remains open.

## Local verification

| Suite or check | Observed result |
| --- | --- |
| Maven Wrapper `clean verify`, Java 17 and PostgreSQL 17.12 | 73 passed, zero failures, errors or skips. This includes 14 PostgreSQL lifecycle cases and 59 other backend cases. |
| Vitest, Node.js 24.22.3 | 29 passed across three files, zero failures or skips. |
| Playwright, Chromium 156 | 5 passed, zero failures or skips. The final run took 38.7 seconds including setup. |
| Frontend install, lint, type check and production build | `npm ci` passed. ESLint passed with zero warnings. TypeScript passed. Next.js produced a static build. |

The initial browser runs exposed ambiguous selectors on the input alert and rejected report. The tests now target the relevant UI regions. Failed and rejected reports show the shared terminal reason once above the check list, and keep distinct per-check reasons and outcome labels. The score policy remains v1.

See [the Stage 4 evidence log](../codex-evidence/04-test.md) for commands, tooling and hosted workflow records.

## Outstanding release checks

Production verification remains open for three live public-repository release scans, the separate ten-run live timing sample, deployed OSV and GitHub quotas, and hosted database and CORS behavior. Provider fixtures verify response and recovery behavior independently of live quotas.

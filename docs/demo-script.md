# Four-minute demo script

## Prepare

Open the [production frontend](https://devguard-ai-frontend.vercel.app). Check readiness using the [deployment guide](deployment-guide.md#automated-release-checks). Run the small-repository scenario once ahead of recording so there is a recent report to reopen. For a local rehearsal, follow the [README](../README.md#run-locally). Compare the report’s pinned SHA to GitHub. Keep the API and frontend visible in separate tabs only if the API is part of the walkthrough.

Use actual scan output for the live segment. The [verified fixture screenshot](images/report-fixture.png) can illustrate a provisional report if OSV is inaccessible or the live repository has no findings. Identify it as a controlled test case. Allow up to a minute for the scan and use that time to explain the pipeline.

## Reproducible scenarios

1. **Small repository.** Submit `https://github.com/octocat/Hello-World`. Stage 8 verified that the repository is public and its default branch is `master`. Compare the reported pinned SHA against the default branch at scan time. Inspect README/test presence, then open history and download JSON. The repository can change, so present the actual state and findings from the run.
2. **Partial repository.** After the first scan finishes, submit `https://github.com/mohith0704/devguard-ai` and open **Inspection scope**. The reported historical production scan pinned `2ab6f494c2915e1bc4bd5eda3993ebf723fd7200`, saw 127 tree entries, used all 50 file reads, and made 53 GitHub requests. Its provisional 100/100 evaluated only 35 possible points. The Spring Boot parent left Maven metadata unresolved, and the private-key marker came from a synthetic test fixture. Preserve this distinction when explaining the finding. A fresh scan follows today's default branch and may produce different counts, findings or scores.

## Walkthrough

| Segment | Show | Say |
| --- | --- | --- |
| 0:00–0:35 | Landing page and check overview | “Before contributing to a repository, I want to see the security and maintenance signals I can verify quickly. DevGuard puts those findings in one report and ties them to a specific revision.” |
| 0:35–1:10 | Enter a public GitHub URL and select **Analyze Repository** | “The scanner checks public visibility, resolves the default branch to a commit, and reads files by SHA. The browser polls until the scan reaches a terminal state.” |
| 1:10–1:55 | Progress view or the prepared report while waiting | “The static Next.js frontend talks to a Java 17 Spring Boot API. Two workers bound scan concurrency. GitHub provides repository data, OSV matches supported dependency versions, and PostgreSQL stores the sanitized report. Repository content is processed as data.” |
| 1:55–2:55 | Pinned commit, **Findings**, **Check outcomes**, **Score deductions** | “This SHA identifies what was inspected. Here are the actual findings and their evidence. Known credential signatures are redacted. A partial report shows its coverage gaps, and a provisional score uses completed checks only.” Point to the observed state and reason. If the report has zero findings, describe the inspected scope. |
| 2:55–3:30 | Select a previous scan and **Download JSON** | “History lets me revisit a recent scan. The download contains the same sanitized findings, scope and deductions as the results API.” Open the downloaded file and point to its scan ID and commit. |
| 3:30–4:10 | **Inspection scope** and release checklist | “The MVP supports public repositories, known credential signatures, npm lockfiles and exact Maven versions. File presence is a maintenance signal. Future work includes broader dependency formats, stronger ingress rate controls and hosted provider verification.” |

If the live request reaches a provider limit, show the resulting message and reopen the prepared report. For a recording, describe the live outcome before switching to earlier or fixture evidence. [User guide](user-guide.md) · [Release checklist](release-checklist.md)

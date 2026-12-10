# Four-minute demo script

## Prepare

Start the local backend, PostgreSQL and frontend using the [README](../README.md#run-locally). Check readiness and provider access. Choose a small public repository and run one scan ahead of the recording so there is a recent report to reopen. Compare the report’s pinned SHA to GitHub. Keep the API and frontend visible in separate tabs only if the API is part of the walkthrough.

Use actual scan output for the live segment. The [verified fixture screenshot](images/report-fixture.png) can illustrate a provisional report if OSV is inaccessible or the live repository has no findings. Identify it as a controlled test case. Allow up to a minute for the scan and use that time to explain the pipeline.

| Segment | Show | Say |
| --- | --- | --- |
| 0:00–0:35 | Landing page and check overview | “Before contributing to a repository, I want to see the security and maintenance signals I can verify quickly. DevGuard puts those findings in one report and ties them to a specific revision.” |
| 0:35–1:10 | Enter a public GitHub URL and select **Analyze Repository** | “The scanner checks public visibility, resolves the default branch to a commit, and reads files by SHA. The browser polls until the scan reaches a terminal state.” |
| 1:10–1:55 | Progress view or the prepared report while waiting | “The static Next.js frontend talks to a Java 17 Spring Boot API. Two workers bound scan concurrency. GitHub provides repository data, OSV matches supported dependency versions, and PostgreSQL stores the sanitized report. Repository content is processed as data.” |
| 1:55–2:55 | Pinned commit, **Findings**, **Check outcomes**, **Score deductions** | “This SHA identifies what was inspected. Here are the actual findings and their evidence. Known credential signatures are redacted. A partial report shows its coverage gaps, and a provisional score uses completed checks only.” Point to the observed state and reason. If the report has zero findings, describe the inspected scope. |
| 2:55–3:30 | Select a previous scan and **Download JSON** | “History lets me revisit a recent scan. The download contains the same sanitized findings, scope and deductions as the results API.” Open the downloaded file and point to its scan ID and commit. |
| 3:30–4:10 | **Inspection scope** and release checklist | “The MVP supports public repositories, known credential signatures, npm lockfiles and exact Maven versions. File presence is a maintenance signal. Future work includes broader dependency formats, stronger ingress rate controls and hosted provider verification.” |

If the live request reaches a provider limit, show the resulting message and reopen the prepared report. For a recording, describe the live outcome before switching to earlier or fixture evidence. [User guide](user-guide.md) · [Release checklist](release-checklist.md)

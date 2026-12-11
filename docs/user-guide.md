# User guide

## Scan a repository

1. Open DevGuard AI and enter a public GitHub repository as `owner/repo` or `https://github.com/owner/repo`.
2. Select **Analyze Repository**. The interface polls while the scan is queued or running. If GitHub limits requests or all workers are occupied, follow the retry message.
3. Open **Scan results** and check the repository name and commit SHA. Evidence links, when available, open files at that revision. A new scan can resolve a different commit if the default branch has moved.

Private and missing repositories produce the same unavailable outcome. A provider or storage error can also prevent a report from completing. For a delayed result, use **Check scan again** when shown or reopen the scan through history if it passed public verification.

## Read the findings

| Severity | Example | How to interpret it |
| --- | --- | --- |
| High | A potential credential signature | Investigate the reported path and line. The match is a potential exposure and DevGuard withholds the credential value. |
| Medium | An OSV advisory or unpinned third-party action | Read the package, installed version and advisory ID, or review the workflow reference at the pinned revision. OSV batch results use a default medium severity. |
| Low | A missing recognized README or test path | Review the documentation and repository layout. DevGuard reports file presence using naming conventions. |

A **Completed** scan finished all applicable checks within their supported scope. **Partial** means at least some usable evidence is available alongside incomplete checks. **Failed** means the scan could not yield usable results. **Rejected** means repository access or public visibility could not be confirmed. Inspect **Check outcomes** and **Inspection scope** for skipped files, unsupported inputs, provider errors and limits. Zero reported findings describe only the inspected scope.

A credential match under a test or fixture path may be synthetic. Check the source before deciding how to handle the finding. The scanner retains the match and its severity.

## Understand the score

**Health score** reflects detected findings and deductions under the versioned scoring policy. On a partial scan, the **Provisional score** is normalized from completed checks only. The **Score deductions** section shows the evaluated weight and the excluded checks. The report shows the evaluated weight alongside the provisional score. For example, 100/100 with 35 points evaluated means the completed checks earned all 35 available points. Security coverage remains incomplete. A scan with no completed checks has no score. Compare complete scores only when they use the same policy and ruleset. [Scoring policy](scoring-policy.md)

## Reopen and download reports

Use **View history** after entering the repository, or select an entry under **Recent scans** after analysis. History includes public-verified terminal scans from the last seven days, subject to the 20-record retention limit. Select a row to load its report.

Select **Download JSON** in a terminal report. The file uses a scan-specific name and contains the same sanitized results, scope and score breakdown as the results endpoint. An active scan must finish before a report is available. [API contract](api-contract.md)

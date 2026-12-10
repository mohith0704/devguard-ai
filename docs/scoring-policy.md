# Scoring policy v1

The score represents checks within the reported scope at a pinned commit. It is a prioritization signal, with every deduction tied to a check and sanitized evidence. Record policy and ruleset versions with the scan.

| Check | Weight | Deduction rule |
| --- | ---: | --- |
| Secrets | 35 | 20 per distinct high-severity match location, capped at 35 |
| Dependency advisories | 30 | 8 per distinct ecosystem/package/version/advisory tuple, capped at 30 |
| Workflow pinning | 15 | 5 per distinct unpinned external action location, capped at 15 |
| README | 10 | 10 when absence is established |
| Test presence | 10 | 10 when absence is established |

Severity is rule-based. Credential signature matches are high severity as potential exposures. Dependency advisories are medium with `severitySource=policy_default` and provider severity unknown, since batch results do not supply CVSS. Workflow pinning is medium. Missing README and tests are low. These labels prioritize follow-up and do not measure exploitability. Deduplicate stable finding keys before applying group caps. Dependency findings include a representative evidence path and may share additional safe paths.

A fully completed scan scores 100 minus the total deductions. For partial scans let W be the sum of weights for completed checks only and D their capped deductions. Score is round-half-up(100 × (W − D) / W). Expose W out of 100, earned and possible points per completed check, non-scored check statuses and all observed findings, including findings from incomplete checks. If W is zero, show score unavailable with the check outcomes. Failed and rejected scans have no score. Partial scores are provisional and exclude incomplete checks even when those checks produced a confirmed finding.

Example. A complete scan with one credential finding, one advisory and no README scores 62. If the dependency check was partial, its confirmed advisory remains visible. The provisional score is 57, from 40 earned points out of 70. Only compare complete scores with the same policy and ruleset versions. Show partial scores without deltas or rankings. Advisory changes can affect scores for repeated scans of the same commit.

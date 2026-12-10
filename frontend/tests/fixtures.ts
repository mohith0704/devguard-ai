import type { ScanResults, ScanStatus } from "../lib/types";

export const scan: ScanStatus = {
  id: "4c284fe0-66af-4f1e-96b4-9393a1e1499d",
  repository: "demo/fixture",
  state: "partial",
  acceptedAt: "2026-12-10T12:00:00Z",
  deadlineAt: "2026-12-10T12:01:00Z",
  finishedAt: "2026-12-10T12:00:04Z",
  commitSha: "a42119e422101eb68f40368b2b802db848fefb85",
  reasonCode: "OSV_UNAVAILABLE",
  score: 71,
};

export const report: ScanResults = {
  schemaVersion: 1, scan, rulesetVersion: "2", policyVersion: "1",
  scope: {
    caps: { treeEntries: 5000, fileBytes: 262144, githubRequests: 60 },
    treeEntries: 39, treeBytes: 12490, treeComplete: true, githubRequests: 18, blobAttempts: 15,
    blobBytes: 44501, omissions: { OSV_UNAVAILABLE: 1 },
  },
  findings: [{
    id: "0001", checkId: "secrets", ruleId: "GITHUB_TOKEN", severity: "high",
    severitySource: "policy_rule", message: "Potential credential signature detected.",
    evidence: { path: "config/settings.ts", line: 14, occurrence: null },
  }],
  checks: [
    { id: "secrets", outcome: "completed", reasonCodes: [], counts: { filesInspected: 15 }, paths: [] },
    { id: "dependency-osv", outcome: "failed", reasonCodes: ["OSV_UNAVAILABLE"], counts: { packagesQueried: 8 }, paths: [] },
    { id: "workflow-pinning", outcome: "completed", reasonCodes: [], counts: {}, paths: [] },
    { id: "readme", outcome: "completed", reasonCodes: [], counts: { observed: 1 }, paths: ["README.md"] },
    { id: "test-presence", outcome: "completed", reasonCodes: [], counts: { observed: 1 }, paths: ["tests/smoke.test.ts"] },
  ],
  scoreBreakdown: {
    value: 71, provisional: true, evaluatedWeight: 70, earnedPoints: 50,
    checks: [
      { checkId: "secrets", outcome: "completed", weight: 35, deductedPoints: 20, earnedPoints: 15 },
      { checkId: "dependency-osv", outcome: "failed", weight: 30, deductedPoints: null, earnedPoints: null },
      { checkId: "workflow-pinning", outcome: "completed", weight: 15, deductedPoints: 0, earnedPoints: 15 },
      { checkId: "readme", outcome: "completed", weight: 10, deductedPoints: 0, earnedPoints: 10 },
      { checkId: "test-presence", outcome: "completed", weight: 10, deductedPoints: 0, earnedPoints: 10 },
    ],
  },
};

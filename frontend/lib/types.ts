export type ScanState = "accepted" | "running" | "completed" | "partial" | "failed" | "rejected";
export type CheckOutcome = "completed" | "partial" | "skipped" | "failed";
export type Severity = "high" | "medium" | "low";

export interface ScanStatus {
  id: string;
  repository: string;
  state: ScanState;
  acceptedAt: string;
  deadlineAt: string;
  finishedAt: string | null;
  commitSha: string | null;
  reasonCode: string | null;
  score: number | null;
}

export interface ScanCheck {
  id: string;
  outcome: CheckOutcome;
  reasonCodes: string[];
  counts: Record<string, number>;
  paths: string[];
}

export interface Finding {
  id: string;
  checkId: string;
  ruleId: string;
  severity: Severity;
  severitySource: string;
  message: string;
  evidence: {
    path: string | null;
    line: number | null;
    occurrence: number | null;
    ecosystem?: string;
    packageName?: string;
    version?: string;
    advisoryId?: string;
    advisoryModifiedAt?: string;
    context?: "test_or_fixture";
  };
}

export interface Scope {
  caps: Record<string, number>;
  treeEntries: number;
  treeBytes: number;
  treeComplete: boolean;
  githubRequests: number;
  blobAttempts: number;
  blobBytes: number;
  omissions: Record<string, number>;
}

export interface ScoreBreakdown {
  value: number;
  provisional: boolean;
  evaluatedWeight: number;
  earnedPoints: number;
  checks: {
    checkId: string;
    outcome: CheckOutcome;
    weight: number;
    deductedPoints: number | null;
    earnedPoints: number | null;
  }[];
}

export interface ScanResults {
  schemaVersion: number;
  scan: ScanStatus;
  rulesetVersion: string;
  policyVersion: string;
  scope: Scope;
  checks: ScanCheck[];
  findings: Finding[];
  scoreBreakdown: ScoreBreakdown | null;
}

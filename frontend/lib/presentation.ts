const labels: Record<string, string> = {
  accepted: "Queued", running: "Analyzing", completed: "Completed", partial: "Partial",
  failed: "Failed", rejected: "Rejected", skipped: "Skipped",
  secrets: "Secret signatures", "dependency-osv": "Dependency advisories", "workflow-pinning": "Workflow pinning",
  readme: "README presence", "test-presence": "Test file presence",
  githubRequests: "GitHub requests", blobAttempts: "File reads", blobBytes: "File content",
  treeEntries: "Tree entries", treeBytes: "Tree data", fileBytes: "Per-file size",
  osvRequests: "OSV requests", dependencyTuples: "Dependency versions", scanSeconds: "Scan duration (seconds)",
  filesInspected: "Files inspected", observed: "Observed", findings: "Findings",
  packagesCollected: "Versions collected", packagesQueried: "Versions queried", packagesEvaluated: "Versions evaluated",
  REPOSITORY_UNAVAILABLE: "The repository is private, missing, or unavailable.",
  GITHUB_UNAVAILABLE: "GitHub could not provide the requested repository data.",
  GITHUB_HTTP_ERROR: "GitHub returned an error for the requested repository data.",
  GITHUB_INVALID_RESPONSE: "GitHub returned an invalid repository response.",
  GITHUB_TIMEOUT: "The GitHub request timed out.",
  OSV_UNAVAILABLE: "The OSV advisory service was unavailable.",
  PROVIDER_COOLDOWN: "GitHub temporarily limited requests.",
  DEADLINE_EXCEEDED: "The scan reached its time limit.",
  CHECKS_INCOMPLETE: "Some checks could not finish.",
  LIMIT_REACHED: "The scan reached a configured limit.",
  GITHUB_TREE_TRUNCATED: "GitHub returned a truncated inventory.",
  NPM_LOCK_MISSING: "An npm manifest had no supported lockfile.",
  UNRESOLVED_MAVEN_MODEL: "Some Maven metadata requires model resolution.",
  OSV_PAGINATION_UNFOLLOWED: "Additional advisory pages were outside scope.",
  CHECKS_NOT_IMPLEMENTED: "This check was unavailable in the scanner version used.",
};

export function label(code: string): string {
  if (labels[code]) return labels[code];
  return code.replace(/([a-z])([A-Z])/g, "$1 $2").replaceAll("_", " ")
    .toLowerCase().replace(/^[a-z]/, char => char.toUpperCase());
}

export function formatDate(date: string): string {
  const parsed = new Date(date);
  return Number.isNaN(parsed.valueOf()) ? "Time unavailable" : new Intl.DateTimeFormat(
    undefined, { dateStyle: "medium", timeStyle: "short" },
  ).format(parsed);
}

export function bytes(value: number): string {
  if (value < 1024) return `${value} B`;
  if (value < 1024 * 1024) return `${Number((value / 1024).toFixed(1))} KiB`;
  return `${Number((value / (1024 * 1024)).toFixed(1))} MiB`;
}

package dev.devguard.scan;

import java.util.List;
import java.util.Map;

record ScanResults(int schemaVersion, ScanStatus scan, String rulesetVersion, String policyVersion,
                   Scope scope, List<Check> checks, List<Finding> findings, Object scoreBreakdown) {
    record Scope(Map<String, Integer> caps, int treeEntries, int treeBytes, boolean treeComplete,
                 int githubRequests, int blobAttempts, long blobBytes, Map<String, Integer> omissions) {}

    record Check(String id, String outcome, List<String> reasonCodes, Map<String, Integer> counts,
                 List<String> paths) {}

    record Finding(String id, String checkId, String ruleId, String severity, String severitySource,
                   String message, Evidence evidence) {}

    record Evidence(String path, Integer line, Integer occurrence) {}

    record Report(ScanStatus.State state, String reason, Scope scope, List<Check> checks, List<Finding> findings) {}
}

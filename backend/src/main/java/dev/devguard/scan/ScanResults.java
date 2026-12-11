package dev.devguard.scan;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;

record ScanResults(int schemaVersion, ScanStatus scan, String rulesetVersion, String policyVersion,
                   Scope scope, List<Check> checks, List<Finding> findings, HealthScoring.Breakdown scoreBreakdown) {
    record Scope(Map<String, Integer> caps, int treeEntries, int treeBytes, boolean treeComplete,
                 int githubRequests, int blobAttempts, long blobBytes, Map<String, Integer> omissions) {}

    record Check(String id, String outcome, List<String> reasonCodes, Map<String, Integer> counts,
                 List<String> paths) {}

    record Finding(String id, String checkId, String ruleId, String severity, String severitySource,
                   String message, Evidence evidence) {}

    record Evidence(String path, Integer line, Integer occurrence, @JsonIgnore Integer fileOrdinal,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String ecosystem,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String packageName,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String version,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String advisoryId,
                    @JsonInclude(JsonInclude.Include.NON_NULL) Instant advisoryModifiedAt,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String context) {
        Evidence(String path, Integer line, Integer occurrence) {
            this(path, line, occurrence, null, null, null, null, null, null, null);
        }

        static Evidence location(String path, Integer line, Integer occurrence, int ordinal) {
            return new Evidence(path, line, occurrence, ordinal, null, null, null, null, null, null);
        }

        static Evidence secret(String path, int line, int ordinal, boolean testOrFixture) {
            return new Evidence(path, line, null, ordinal, null, null, null, null, null,
                    testOrFixture ? "test_or_fixture" : null);
        }

        static Evidence advisory(String path, DependencyManifests.Coordinate coordinate, OsvClient.Advisory advisory) {
            return new Evidence(path, null, null, null, coordinate.ecosystem(), coordinate.name(),
                    coordinate.version(), advisory.id(), advisory.modified(), null);
        }
    }

    record Report(ScanStatus.State state, String reason, Scope scope, List<Check> checks, List<Finding> findings) {}
}

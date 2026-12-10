package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HealthScoringTest {
    private static final List<String> IDS = List.of("secrets", "dependency-osv", "workflow-pinning", "readme", "test-presence");
    private final ScanResults.Finding secret = finding("1", "secrets", "GITHUB_TOKEN", "high",
            ScanResults.Evidence.location("source.txt", 3, null, 1));
    private final ScanResults.Finding advisory = finding("2", "dependency-osv", "DEPENDENCY_ADVISORY", "medium",
            ScanResults.Evidence.advisory("package-lock.json", new DependencyManifests.Coordinate("npm", "demo", "1.0.0"),
                    new OsvClient.Advisory("CVE-2020-1234", null)));
    private final ScanResults.Finding readme = finding("3", "readme", "README_ABSENT", "low",
            new ScanResults.Evidence(null, null, null));

    @Test
    void completeAndProvisionalScoresMatchThePublishedExamples() {
        var findings = List.of(secret, advisory, readme);
        var complete = HealthScoring.calculate(report(ScanStatus.State.COMPLETED, Map.of(), findings));
        assertThat(complete.value()).isEqualTo(62);
        assertThat(complete.evaluatedWeight()).isEqualTo(100);
        assertThat(complete.provisional()).isFalse();

        var partial = HealthScoring.calculate(report(ScanStatus.State.PARTIAL, Map.of("dependency-osv", "partial"), findings));
        assertThat(partial.value()).isEqualTo(57);
        assertThat(partial.evaluatedWeight()).isEqualTo(70);
        assertThat(partial.earnedPoints()).isEqualTo(40);
        assertThat(partial.provisional()).isTrue();
        assertThat(partial.checks().get(1).deductedPoints()).isNull();
    }

    @Test
    void deduplicatesSecretLocationsAndAdvisoryCoordinatesAndCapsDeductions() {
        var duplicateSecret = finding("4", "secrets", "AWS_ACCESS_KEY_ID", "high", secret.evidence());
        var distinctSecret = finding("5", "secrets", "AWS_ACCESS_KEY_ID", "high",
                ScanResults.Evidence.location("source.txt", 4, null, 1));
        var duplicateAdvisory = finding("6", "dependency-osv", "DEPENDENCY_ADVISORY", "medium",
                ScanResults.Evidence.advisory("nested/package-lock.json",
                        new DependencyManifests.Coordinate("npm", "demo", "1.0.0"),
                        new OsvClient.Advisory("CVE-2020-1234", null)));
        var result = HealthScoring.calculate(report(ScanStatus.State.COMPLETED, Map.of(),
                List.of(secret, duplicateSecret, advisory, duplicateAdvisory)));
        assertThat(result.value()).isEqualTo(72);
        var capped = HealthScoring.calculate(report(ScanStatus.State.COMPLETED, Map.of(),
                List.of(secret, duplicateSecret, distinctSecret)));
        assertThat(capped.value()).isEqualTo(65);
    }

    @Test
    void noCompletedChecksOrFailedScansHaveNoScore() {
        var skipped = IDS.stream().collect(java.util.stream.Collectors.toMap(id -> id, id -> "skipped"));
        assertThat(HealthScoring.calculate(report(ScanStatus.State.PARTIAL, skipped, List.of(secret)))).isNull();
        assertThat(HealthScoring.calculate(report(ScanStatus.State.FAILED, Map.of(), List.of(secret)))).isNull();
    }

    private ScanResults.Report report(ScanStatus.State state, Map<String, String> outcomes,
                                      List<ScanResults.Finding> findings) {
        var checks = IDS.stream().map(id -> new ScanResults.Check(id, outcomes.getOrDefault(id, "completed"),
                List.of(), Map.of(), List.of())).toList();
        return new ScanResults.Report(state, null, RepositoryChecks.emptyScope(null), checks, findings);
    }

    private ScanResults.Finding finding(String id, String check, String rule, String severity, ScanResults.Evidence evidence) {
        return new ScanResults.Finding(id, check, rule, severity, "policy_rule", "", evidence);
    }
}

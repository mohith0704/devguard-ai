package dev.devguard.scan;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

final class HealthScoring {
    static final String VERSION = "1";
    private static final List<Rule> RULES = List.of(
            new Rule("secrets", 35, 20), new Rule("dependency-osv", 30, 8),
            new Rule("workflow-pinning", 15, 5), new Rule("readme", 10, 10), new Rule("test-presence", 10, 10));

    private HealthScoring() {}

    record Deduction(String checkId, String outcome, int weight, Integer deductedPoints, Integer earnedPoints) {}
    record Breakdown(int value, boolean provisional, int evaluatedWeight, int earnedPoints, List<Deduction> checks) {}
    private record Rule(String id, int weight, int pointsPerFinding) {}
    private record Location(String path, Integer fileOrdinal, Integer line, Integer occurrence, String fallback) {}
    private record AdvisoryKey(String ecosystem, String name, String version, String id) {}

    static Breakdown calculate(ScanResults.Report report) {
        if (report.state() != ScanStatus.State.COMPLETED && report.state() != ScanStatus.State.PARTIAL) {
            return null;
        }
        var checks = report.checks().stream().collect(Collectors.toMap(ScanResults.Check::id, Function.identity()));
        var deductions = new ArrayList<Deduction>();
        int evaluatedWeight = 0;
        int earned = 0;
        for (Rule rule : RULES) {
            var check = checks.get(rule.id());
            String outcome = check == null ? "skipped" : check.outcome();
            if (!"completed".equals(outcome)) {
                deductions.add(new Deduction(rule.id(), outcome, rule.weight(), null, null));
                continue;
            }
            var keys = new HashSet<>();
            for (var finding : report.findings()) {
                if (counts(rule, finding)) {
                    keys.add(key(finding));
                }
            }
            int deduction = Math.min(rule.weight(), keys.size() * rule.pointsPerFinding());
            deductions.add(new Deduction(rule.id(), outcome, rule.weight(), deduction, rule.weight() - deduction));
            evaluatedWeight += rule.weight();
            earned += rule.weight() - deduction;
        }
        if (evaluatedWeight == 0) {
            return null;
        }
        // All inputs are nonnegative integers. Doubling the numerator implements round-half-up exactly.
        int score = (200 * earned + evaluatedWeight) / (2 * evaluatedWeight);
        return new Breakdown(score, report.state() == ScanStatus.State.PARTIAL, evaluatedWeight, earned,
                List.copyOf(deductions));
    }

    private static boolean counts(Rule rule, ScanResults.Finding finding) {
        if (!rule.id().equals(finding.checkId())) {
            return false;
        }
        return switch (rule.id()) {
            case "secrets" -> "high".equals(finding.severity());
            case "dependency-osv" -> "DEPENDENCY_ADVISORY".equals(finding.ruleId());
            case "workflow-pinning" -> "ACTION_NOT_PINNED".equals(finding.ruleId());
            case "readme" -> "README_ABSENT".equals(finding.ruleId());
            case "test-presence" -> "TEST_FILES_ABSENT".equals(finding.ruleId());
            default -> false;
        };
    }

    private static Object key(ScanResults.Finding finding) {
        var evidence = finding.evidence();
        return switch (finding.checkId()) {
            case "secrets", "workflow-pinning" -> new Location(evidence.path(),
                    evidence.path() == null ? evidence.fileOrdinal() : null, evidence.line(), evidence.occurrence(),
                    evidence.path() == null && evidence.fileOrdinal() == null ? finding.id() : null);
            case "dependency-osv" -> new AdvisoryKey(evidence.ecosystem(), evidence.packageName(),
                    evidence.version(), evidence.advisoryId());
            default -> finding.ruleId();
        };
    }
}

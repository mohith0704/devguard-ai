package dev.devguard.scan;

import dev.devguard.scan.ScanResults.Check;
import dev.devguard.scan.ScanResults.Evidence;
import dev.devguard.scan.ScanResults.Finding;
import dev.devguard.scan.ScanResults.Report;
import dev.devguard.scan.ScanResults.Scope;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class RepositoryChecks {
    private static final int MAX_FINDINGS = 500;
    private static final int MAX_EVIDENCE_PATHS = 20;
    private static final Pattern WORKFLOW = Pattern.compile("\\.github/workflows/[^/]+\\.ya?ml", Pattern.CASE_INSENSITIVE);
    private static final Pattern README = Pattern.compile("^readme(?:\\.(?:md|rst|txt))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TEST = Pattern.compile(
            "(?:^|/)(?:tests?|__tests__)/|(?:^|/)[^/]*(?:Test|Tests|IT)\\.java$|\\.(?:test|spec)\\.[cm]?[jt]sx?$");
    private static final Map<String, Integer> CAPS = Map.of(
            "githubRequests", ScanBudget.MAX_REQUESTS, "blobAttempts", ScanBudget.MAX_BLOBS,
            "fileBytes", ScanBudget.MAX_FILE_BYTES, "blobBytes", ScanBudget.MAX_BLOB_BYTES,
            "treeEntries", GithubClient.MAX_TREE_ENTRIES, "treeBytes", GithubClient.MAX_TREE_BYTES,
            "findings", MAX_FINDINGS, "scanSeconds", 60);
    private final GithubClient github;

    RepositoryChecks(GithubClient github) {
        this.github = github;
    }

    static Scope emptyScope(String reason) {
        return new Scope(CAPS, 0, 0, false, 0, 0, 0, reason == null ? Map.of() : Map.of(reason, 1));
    }

    static String messageFor(String rule) {
        return switch (rule) {
            case "README_ABSENT" -> "No recognized root README was found.";
            case "TEST_FILES_ABSENT" -> "No recognized test paths were found.";
            case "ACTION_NOT_PINNED" -> "Third-party action reference is not pinned to a full commit SHA.";
            case "GITHUB_TOKEN", "AWS_ACCESS_KEY_ID", "PRIVATE_KEY_MARKER" -> "Potential credential signature detected.";
            default -> "Repository check finding.";
        };
    }

    Report inspect(String repository, GithubClient.Pin pin, ScanBudget budget) {
        var run = new Analysis(budget);
        GithubClient.Inventory tree;
        int requestsBefore = budget.requests();
        try {
            tree = github.tree(repository, pin.treeSha(), budget);
        } catch (GithubClient.Failure failure) {
            return run.unavailable(failure.reason, budget.requests() > requestsBefore);
        }
        return run.inspect(repository, tree);
    }

    private final class Analysis {
        private final ScanBudget budget;
        private final CheckProgress readme = new CheckProgress("readme");
        private final CheckProgress tests = new CheckProgress("test-presence");
        private final CheckProgress workflows = new CheckProgress("workflow-pinning");
        private final CheckProgress secrets = new CheckProgress("secrets");
        private final List<Finding> findings = new ArrayList<>();
        private final Map<String, Integer> omissions = new LinkedHashMap<>();

        Analysis(ScanBudget budget) {
            this.budget = budget;
        }

        Report unavailable(String reason, boolean attempted) {
            omit(reason);
            readme.started = attempted;
            tests.started = attempted;
            for (CheckProgress progress : List.of(readme, tests, workflows, secrets)) {
                progress.gap(reason);
            }
            return report(ScanStatus.State.FAILED, reason, 0, 0, false);
        }

        Report inspect(String repository, GithubClient.Inventory tree) {
            tree.reasons().forEach(reason -> {
                omit(reason);
                List.of(readme, tests, workflows, secrets).forEach(check -> check.gap(reason));
            });
            List<GithubClient.TreeEntry> files = tree.entries().stream()
                    .filter(this::regularFile)
                    .sorted(Comparator.comparing((GithubClient.TreeEntry entry) -> !isWorkflow(entry))
                            .thenComparing(GithubClient.TreeEntry::path)).toList();

            inspectPresence(readme, files, README, "README_ABSENT");
            inspectPresence(tests, files, TEST, "TEST_FILES_ABSENT");

            for (var entry : files) {
                if (budget.workExpired()) {
                    omit("DEADLINE_EXCEEDED");
                    secrets.gap("DEADLINE_EXCEEDED");
                    if (isWorkflow(entry)) {
                        workflows.gap("DEADLINE_EXCEEDED");
                    }
                    break;
                }
                inspectFile(repository, entry);
            }

            String reason = terminalReason();
            boolean evidence = List.of(readme, tests, workflows, secrets).stream()
                    .map(CheckProgress::result).anyMatch(check -> check.outcome().equals("completed")
                            || check.outcome().equals("partial"));
            return report(evidence ? ScanStatus.State.PARTIAL : ScanStatus.State.FAILED, reason,
                    tree.inspected(), tree.bytes(), tree.reasons().isEmpty());
        }

        private String terminalReason() {
            if (omissions.containsKey("DEADLINE_EXCEEDED")) {
                return "DEADLINE_EXCEEDED";
            }
            if (omissions.containsKey("PROVIDER_COOLDOWN")) {
                return "PROVIDER_COOLDOWN";
            }
            if (omissions.keySet().stream().anyMatch(code -> code.endsWith("_LIMIT") || code.equals("LIMIT_REACHED"))) {
                return "LIMIT_REACHED";
            }
            return "CHECKS_INCOMPLETE";
        }

        private boolean regularFile(GithubClient.TreeEntry entry) {
            return switch (entry.kind()) {
                case FILE -> true;
                case DIRECTORY -> false;
                case SYMLINK, GITLINK -> {
                    omit(entry.kind() == GithubClient.EntryKind.SYMLINK ? "SYMLINK" : "GITLINK");
                    if (isWorkflow(entry)) {
                        omit("UNSUPPORTED_WORKFLOW_ENTRY");
                        workflows.gap("UNSUPPORTED_WORKFLOW_ENTRY");
                    }
                    yield false;
                }
            };
        }

        private void inspectPresence(CheckProgress progress, List<GithubClient.TreeEntry> files,
                                     Pattern pattern, String missingRule) {
            progress.started = true;
            for (var file : files) {
                if (pattern.matcher(file.path()).find()) {
                    progress.observed++;
                    String path = SecretSignatures.safePath(file.path());
                    if (path != null && progress.paths.size() < MAX_EVIDENCE_PATHS) {
                        progress.paths.add(path);
                    }
                }
            }
            if (progress.observed == 0 && progress.reasons.isEmpty()) {
                finding(progress, missingRule, "low", new Evidence(null, null, null));
            }
        }

        private void inspectFile(String repository, GithubClient.TreeEntry entry) {
            boolean workflow = isWorkflow(entry);
            byte[] data;
            int startingAttempts = budget.blobs();
            try {
                data = github.blob(repository, entry, budget);
            } catch (GithubClient.Failure failure) {
                fileGap(workflow, failure.reason, budget.blobs() > startingAttempts);
                return;
            }
            String content;
            try {
                content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException binary) {
                excludeContent(workflow, "NON_TEXT_FILE");
                return;
            }
            if (content.indexOf(0) >= 0 || content.startsWith("version https://git-lfs.github.com/spec/v1")) {
                excludeContent(workflow, content.indexOf(0) >= 0 ? "NON_TEXT_FILE" : "GIT_LFS_POINTER");
                return;
            }
            String path = SecretSignatures.safePath(entry.path());
            inspectSecrets(content, path);
            if (workflow) {
                inspectWorkflow(content, path);
            }
        }

        private void excludeContent(boolean workflow, String reason) {
            omit(reason);
            if (workflow) {
                workflows.started = true;
                workflows.gap(reason);
            }
        }

        private void fileGap(boolean workflow, String reason, boolean attempted) {
            omit(reason);
            secrets.started |= attempted;
            secrets.gap(reason);
            if (workflow) {
                workflows.started |= attempted;
                workflows.gap(reason);
            }
        }

        private void inspectSecrets(String content, String path) {
            secrets.started = true;
            int lineNumber = 0;
            for (var lines = content.lines().iterator(); lines.hasNext();) {
                String line = lines.next();
                if (budget.workExpired()) {
                    fileGap(false, "DEADLINE_EXCEEDED", true);
                    return;
                }
                lineNumber++;
                for (var signature : SecretSignatures.SUPPORTED) {
                    if (signature.matches(line)) {
                        finding(secrets, signature.rule(), "high", new Evidence(path, lineNumber, null));
                    }
                }
            }
            secrets.inspected++;
        }

        private void inspectWorkflow(String content, String path) {
            workflows.started = true;
            if (budget.workExpired()) {
                workflows.gap("DEADLINE_EXCEEDED");
                omit("DEADLINE_EXCEEDED");
                return;
            }
            WorkflowCheck.Result result = WorkflowCheck.inspect(content);
            if (result.valid()) {
                workflows.inspected++;
            } else {
                workflows.gap("INVALID_WORKFLOW");
                omit("INVALID_WORKFLOW");
            }
            for (int occurrence = 1; occurrence <= result.unpinned(); occurrence++) {
                if (!finding(workflows, "ACTION_NOT_PINNED", "medium", new Evidence(path, null, occurrence))) {
                    break;
                }
            }
        }

        private boolean finding(CheckProgress check, String rule, String severity, Evidence location) {
            if (findings.size() == MAX_FINDINGS) {
                if (check.reasons.add("FINDING_LIMIT")) {
                    omit("FINDING_LIMIT");
                }
                return false;
            }
            check.findings++;
            findings.add(new Finding(String.format(java.util.Locale.ROOT, "%04d", findings.size() + 1),
                    check.id, rule, severity, "policy_rule", messageFor(rule), location));
            return true;
        }

        private void omit(String reason) {
            omissions.merge(reason, 1, Integer::sum);
        }

        private Report report(ScanStatus.State state, String reason, int entries, int bytes, boolean complete) {
            var deferred = new Check("dependency-osv", "skipped", List.of("CHECKS_NOT_IMPLEMENTED"), Map.of(), List.of());
            return new Report(state, reason, new Scope(CAPS, entries, bytes, complete, budget.requests(),
                    budget.blobs(), budget.blobBytes(), Map.copyOf(omissions)),
                    List.of(secrets.result(), workflows.result(), deferred, readme.result(), tests.result()),
                    List.copyOf(findings));
        }
    }

    private static boolean isWorkflow(GithubClient.TreeEntry entry) {
        return WORKFLOW.matcher(entry.path()).matches();
    }

    private static final class CheckProgress {
        final String id;
        final Set<String> reasons = new LinkedHashSet<>();
        final List<String> paths = new ArrayList<>();
        boolean started;
        int observed;
        int inspected;
        int findings;

        CheckProgress(String id) {
            this.id = id;
        }

        void gap(String reason) {
            reasons.add(reason);
        }

        Check result() {
            String outcome;
            if (reasons.isEmpty()) {
                outcome = "completed";
            } else if (observed > 0 || inspected > 0 || findings > 0) {
                outcome = "partial";
            } else {
                outcome = started ? "failed" : "skipped";
            }
            return new Check(id, outcome, List.copyOf(reasons),
                    Map.of("observed", observed, "filesInspected", inspected, "findings", findings), List.copyOf(paths));
        }
    }
}

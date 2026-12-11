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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class RepositoryChecks {
    static final String RULESET_VERSION = "3";
    private static final int MAX_FINDINGS = 500;
    private static final int MAX_EVIDENCE_PATHS = 20;
    private static final Pattern WORKFLOW = Pattern.compile("\\.github/workflows/[^/]+\\.ya?ml", Pattern.CASE_INSENSITIVE);
    private static final Pattern README = Pattern.compile("^readme(?:\\.(?:md|rst|txt))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TEST = Pattern.compile(
            "(?:^|/)(?:tests?|__tests__)/|(?:^|/)[^/]*(?:Test|Tests|IT)\\.java$|\\.(?:test|spec)\\.[cm]?[jt]sx?$");
    private static final Pattern TEST_OR_FIXTURE = Pattern.compile(
            "(?:^|/)(?:e2e|__fixtures__|fixtures?|testdata)/", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONFIG_FILE = Pattern.compile(
            "(?:\\.env(?:\\..*)?|\\.npmrc|\\.pypirc|\\.netrc|(?:dockerfile|makefile)(?:\\..*)?"
                    + "|.*\\.(?:ya?ml|json|toml|ini|properties|conf|cfg|xml|tf|tfvars|pem|key|p12))");
    private static final Pattern SOURCE_FILE = Pattern.compile(
            ".*\\.(?:[cm]?[jt]sx?|java|kt|py|rb|php|go|rs|cs|sh|bash|ps1|sql|c|cpp|h|swift)");
    private static final Pattern ASSET_FILE = Pattern.compile(
            ".*\\.(?:png|jpe?g|gif|webp|ico|bmp|pdf|woff2?|ttf|mp[34]|zip|gz|jar|class)");
    private static final Set<String> ALTERNATIVE_LOCKS = Set.of("npm-shrinkwrap.json", "yarn.lock", "pnpm-lock.yaml",
            "bun.lock", "bun.lockb");
    private static final Set<String> OTHER_MANIFESTS = Set.of("Cargo.toml", "Cargo.lock", "go.mod", "go.sum",
            "requirements.txt", "pyproject.toml", "Pipfile", "poetry.lock", "Gemfile", "composer.json",
            "build.gradle", "build.gradle.kts", "packages.lock.json", "pubspec.yaml");
    private static final Map<String, Integer> CAPS = Map.of(
            "githubRequests", ScanBudget.MAX_REQUESTS, "blobAttempts", ScanBudget.MAX_BLOBS,
            "fileBytes", ScanBudget.MAX_FILE_BYTES, "blobBytes", ScanBudget.MAX_BLOB_BYTES,
            "treeEntries", GithubClient.MAX_TREE_ENTRIES, "treeBytes", GithubClient.MAX_TREE_BYTES,
            "findings", MAX_FINDINGS, "scanSeconds", 60,
            "osvRequests", ScanBudget.MAX_OSV_REQUESTS, "dependencyTuples", ScanBudget.MAX_PACKAGES);
    private final GithubClient github;
    private final OsvClient osv;

    RepositoryChecks(GithubClient github, OsvClient osv) {
        this.github = github;
        this.osv = osv;
    }

    static Scope emptyScope(String reason) {
        return emptyScope(reason, 0);
    }

    static Scope emptyScope(String reason, int githubRequests) {
        return new Scope(CAPS, 0, 0, false, githubRequests, 0, 0, reason == null ? Map.of() : Map.of(reason, 1));
    }

    static String messageFor(String rule) {
        return switch (rule) {
            case "README_ABSENT" -> "No recognized root README was found.";
            case "DEPENDENCY_ADVISORY" -> "OSV reported an advisory for the exact dependency version.";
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
        private final CheckProgress dependencies = new CheckProgress("dependency-osv");
        private final TreeMap<DependencyManifests.Coordinate, String> packages = new TreeMap<>();
        private int queriedPackages;
        private int evaluatedPackages;
        private int fileOrdinal;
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
            for (CheckProgress progress : List.of(readme, tests, workflows, secrets, dependencies)) {
                progress.gap(reason);
            }
            return report(ScanStatus.State.FAILED, reason, 0, 0, false);
        }

        Report inspect(String repository, GithubClient.Inventory tree) {
            tree.reasons().forEach(reason -> {
                omit(reason);
                List.of(readme, tests, workflows, secrets, dependencies).forEach(check -> check.gap(reason));
            });
            List<GithubClient.TreeEntry> files = tree.entries().stream()
                    .filter(this::regularFile)
                    .sorted(Comparator.comparingInt(RepositoryChecks::filePriority)
                            .thenComparingLong(GithubClient.TreeEntry::size)
                            .thenComparing(GithubClient.TreeEntry::path)).toList();

            inspectPresence(readme, files, README, "README_ABSENT");
            inspectPresence(tests, files, TEST, "TEST_FILES_ABSENT");

            detectDependencyScope(tree.entries());
            for (int index = 0; index < files.size(); index++) {
                var entry = files.get(index);
                if (budget.workExpired()) {
                    omit("DEADLINE_EXCEEDED");
                    secrets.gap("DEADLINE_EXCEEDED");
                    if (files.subList(index, files.size()).stream().anyMatch(RepositoryChecks::isWorkflow)) {
                        workflows.gap("DEADLINE_EXCEEDED");
                    }
                    if (isManifest(entry)) {
                        dependencies.gap("DEADLINE_EXCEEDED");
                    }
                    break;
                }
                fileOrdinal = index + 1;
                inspectFile(repository, entry);
            }

            queryDependencies();
            List<Check> checks = checkResults();
            boolean complete = checks.stream().allMatch(check -> check.outcome().equals("completed"));
            boolean evidence = checks.stream().anyMatch(check -> check.outcome().equals("completed")
                    || check.outcome().equals("partial"));
            return report(complete ? ScanStatus.State.COMPLETED
                            : evidence ? ScanStatus.State.PARTIAL : ScanStatus.State.FAILED,
                    complete ? null : terminalReason(), tree.inspected(), tree.bytes(), tree.reasons().isEmpty());
        }

        private void detectDependencyScope(List<GithubClient.TreeEntry> entries) {
            var locks = new LinkedHashSet<String>();
            for (var entry : entries) {
                if (entry.kind() == GithubClient.EntryKind.FILE && "package-lock.json".equals(basename(entry.path()))) {
                    locks.add(entry.path());
                }
            }
            for (var entry : entries) {
                String name = basename(entry.path());
                if (ALTERNATIVE_LOCKS.contains(name)) {
                    dependencyGap("UNSUPPORTED_LOCKFILE");
                } else if (OTHER_MANIFESTS.contains(name)) {
                    dependencyGap("UNSUPPORTED_DEPENDENCY_ECOSYSTEM");
                } else if (isManifest(entry) && entry.kind() != GithubClient.EntryKind.FILE) {
                    dependencyGap("UNSUPPORTED_MANIFEST_ENTRY");
                } else if ("package.json".equals(name)
                        && !locks.contains(entry.path().substring(0, entry.path().length() - name.length())
                        + "package-lock.json")) {
                    dependencyGap("NPM_LOCK_MISSING");
                }
            }
        }

        private void inspectManifest(GithubClient.TreeEntry entry, byte[] bytes, String path) {
            dependencies.started = true;
            var parsed = "pom.xml".equals(basename(entry.path()))
                    ? DependencyManifests.maven(bytes) : DependencyManifests.npm(bytes);
            parsed.gaps().forEach(this::dependencyGap);
            if (parsed.gaps().isEmpty()) {
                dependencies.inspected++;
            }
            for (var coordinate : parsed.coordinates()) {
                if (!packages.containsKey(coordinate)) {
                    packages.put(coordinate, path);
                } else if (path != null && (packages.get(coordinate) == null || path.compareTo(packages.get(coordinate)) < 0)) {
                    packages.put(coordinate, path);
                }
                if (packages.size() > ScanBudget.MAX_PACKAGES) {
                    packages.pollLastEntry();
                    dependencyGap("DEPENDENCY_TUPLE_LIMIT");
                }
            }
        }

        private void queryDependencies() {
            var sorted = List.copyOf(packages.keySet());
            for (int offset = 0; offset < sorted.size(); offset += ScanBudget.OSV_BATCH_SIZE) {
                var batch = sorted.subList(offset, Math.min(sorted.size(), offset + ScanBudget.OSV_BATCH_SIZE));
                List<OsvClient.Result> results;
                dependencies.started = true;
                int attempts = budget.osvRequests();
                try {
                    results = osv.query(batch, budget);
                } catch (GithubClient.Failure failure) {
                    dependencyGap(failure.reason);
                    if (!failure.reason.equals("OSV_INVALID_RESPONSE")) {
                        break;
                    }
                    continue;
                } finally {
                    if (budget.osvRequests() > attempts) {
                        queriedPackages += batch.size();
                    }
                }
                for (int index = 0; index < results.size(); index++) {
                    var result = results.get(index);
                    var coordinate = batch.get(index);
                    result.gaps().forEach(this::dependencyGap);
                    if (result.gaps().isEmpty()) {
                        evaluatedPackages++;
                    }
                    for (var advisory : result.advisories().stream().sorted(Comparator.comparing(OsvClient.Advisory::id)).toList()) {
                        if (!finding(dependencies, "DEPENDENCY_ADVISORY", "medium",
                                Evidence.advisory(packages.get(coordinate), coordinate, advisory))) {
                            break;
                        }
                    }
                }
            }
        }

        private void dependencyGap(String reason) {
            if (dependencies.reasons.add(reason)) {
                omit(reason);
            }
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
            if (omissions.containsKey("OSV_UNAVAILABLE")) {
                return "OSV_UNAVAILABLE";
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
                if (isManifest(entry)) {
                    dependencies.started |= budget.blobs() > startingAttempts;
                    dependencyGap(failure.reason);
                }
                return;
            }
            String content;
            try {
                content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException binary) {
                excludeContent(entry, "NON_TEXT_FILE");
                return;
            }
            if (content.indexOf(0) >= 0 || content.startsWith("version https://git-lfs.github.com/spec/v1")) {
                excludeContent(entry, content.indexOf(0) >= 0 ? "NON_TEXT_FILE" : "GIT_LFS_POINTER");
                return;
            }
            String path = SecretSignatures.safePath(entry.path());
            inspectSecrets(content, path, testOrFixture(entry.path()));
            if (isManifest(entry)) {
                if (budget.workExpired()) {
                    dependencyGap("DEADLINE_EXCEEDED");
                } else {
                    inspectManifest(entry, data, path);
                }
            }
            if (workflow) {
                inspectWorkflow(content, path);
            }
        }

        private void excludeContent(GithubClient.TreeEntry entry, String reason) {
            omit(reason);
            if (isManifest(entry)) {
                dependencies.started = true;
                dependencyGap(reason);
            }
            if (isWorkflow(entry)) {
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

        private void inspectSecrets(String content, String path, boolean testOrFixture) {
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
                        finding(secrets, signature.rule(), "high",
                                Evidence.secret(path, lineNumber, fileOrdinal, testOrFixture));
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
                if (!finding(workflows, "ACTION_NOT_PINNED", "medium", Evidence.location(path, null, occurrence, fileOrdinal))) {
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
                    check.id, rule, severity, check == dependencies ? "policy_default" : "policy_rule", messageFor(rule), location));
            return true;
        }

        private void omit(String reason) {
            omissions.merge(reason, 1, Integer::sum);
        }

        private Report report(ScanStatus.State state, String reason, int entries, int bytes, boolean complete) {
            return new Report(state, reason, new Scope(CAPS, entries, bytes, complete, budget.requests(),
                    budget.blobs(), budget.blobBytes(), Map.copyOf(omissions)),
                    checkResults(), List.copyOf(findings));
        }

        private List<Check> checkResults() {
            var check = dependencies.result();
            Map<String, Integer> counts = new LinkedHashMap<>(check.counts());
            counts.put("packagesCollected", packages.size());
            counts.put("packagesQueried", queriedPackages);
            counts.put("packagesEvaluated", evaluatedPackages);
            counts.put("osvRequests", budget.osvRequests());
            String outcome = check.outcome();
            if (!check.reasonCodes().isEmpty()) {
                outcome = evaluatedPackages > 0 || dependencies.findings > 0 ? "partial"
                        : dependencies.started ? "failed" : "skipped";
            }
            return List.of(secrets.result(), workflows.result(), new Check(check.id(), outcome,
                    check.reasonCodes(), Map.copyOf(counts), check.paths()), readme.result(), tests.result());
        }
    }

    private static int filePriority(GithubClient.TreeEntry entry) {
        if (isManifest(entry)) return 0;
        if (isWorkflow(entry)) return 1;
        String name = basename(entry.path()).toLowerCase(Locale.ROOT);
        if (CONFIG_FILE.matcher(name).matches()) return 2;
        if (SOURCE_FILE.matcher(name).matches() || testOrFixture(entry.path())) return 3;
        return ASSET_FILE.matcher(name).matches() ? 5 : 4;
    }

    private static boolean testOrFixture(String path) {
        return TEST.matcher(path).find() || TEST_OR_FIXTURE.matcher(path).find();
    }

    private static String basename(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static boolean isManifest(GithubClient.TreeEntry entry) {
        String name = basename(entry.path());
        return "package-lock.json".equals(name) || "pom.xml".equals(name);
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

package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RepositoryIngestionTest {
    private static final String REPO = "sample/repo";
    private static final String TREE = "a".repeat(40);
    private static final String BASE = "/repos/" + REPO + "/git/";
    private static final String TREE_REQUEST = BASE + "trees/" + TREE + "?recursive=1";
    private final GithubClient.Pin pin = new GithubClient.Pin("b".repeat(40), TREE);
    private final Map<String, byte[]> responses = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private final ScanBudget budget = new ScanBudget(Duration.ofSeconds(60), System::nanoTime);
    private HttpServer server;
    private GithubClient client;
    private RepositoryChecks checks;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String url = exchange.getRequestURI().toString();
            requests.add(url);
            byte[] body = responses.get(url);
            reply(exchange, body == null ? 404 : 200, body == null ? bytes("{}") : body);
        });
        server.start();
        Clock clock = Clock.systemUTC();
        client = new GithubClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "",
                json, new Admission(clock), clock);
        checks = new RepositoryChecks(client);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void checksOnlyPinnedFilesAndNeverPublishesCredentialOrActionValues() throws Exception {
        String fakeSecret = "ghp_" + "F".repeat(36);
        var credentials = file("private/" + fakeSecret + ".txt", "line one\n" + fakeSecret);
        var readme = file("README.md", "sample");
        var test = file("src/ExampleTest.java", "// fixture");
        var workflow = file(".github/workflows/test.yml", """
                jobs:
                  tests:
                    steps:
                      - uses: third-party/action@floating-tag
                      - uses: third-party/action@aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
                      - uses: ./local
                      - uses: docker://image:tag
                  release:
                    uses: third-party/reusable/.github/workflows/release.yml@v1
                """);
        tree(false, List.of(credentials, readme, test, workflow, entry("link", "120000", "blob"),
                entry("vendor", "160000", "commit")));
        var result = checks.inspect(REPO, pin, budget);

        assertThat(requests).containsExactly(TREE_REQUEST, blobUrl(workflow), blobUrl(readme), blobUrl(credentials),
                blobUrl(test));
        assertThat(result.scope().treeComplete()).isTrue();
        assertThat(result.state()).isEqualTo(ScanStatus.State.PARTIAL);
        assertThat(result.findings()).extracting(ScanResults.Finding::ruleId)
                .containsExactly("ACTION_NOT_PINNED", "ACTION_NOT_PINNED", "GITHUB_TOKEN");
        assertThat(result.findings().get(2).evidence()).isEqualTo(new ScanResults.Evidence(null, 2, null));
        assertThat(check(result, "readme").paths()).containsExactly("README.md");
        assertThat(check(result, "test-presence").paths()).containsExactly("src/ExampleTest.java");
        assertThat(check(result, "dependency-osv").outcome()).isEqualTo("skipped");
        assertThat(json.writeValueAsString(result)).doesNotContain(fakeSecret, "floating-tag", "third-party/action");
    }

    @Test
    void truncatedInventoryCannotProveAbsenceButKeepsPositivePaths() throws Exception {
        tree(true, List.of(file("README.md", "sample"), file("docs/not-a-test.md", "guide")));
        var result = checks.inspect(REPO, pin, budget);
        assertThat(check(result, "readme").outcome()).isEqualTo("partial");
        assertThat(check(result, "readme").paths()).containsExactly("README.md");
        assertThat(check(result, "test-presence").reasonCodes()).contains("GITHUB_TREE_TRUNCATED");
        assertThat(result.findings()).isEmpty();
    }

    @Test
    void enforcesTreeEntryLimitAndPreservesParsedPrefix() throws Exception {
        var entries = new ArrayList<Map<String, Object>>();
        entries.add(file("README.md", "sample"));
        IntStream.range(0, 5000).forEach(index -> entries.add(entry("dir" + index, "040000", "tree")));
        tree(false, entries);
        var result = client.tree(REPO, TREE, budget);
        assertThat(result.inspected()).isEqualTo(5000);
        assertThat(result.entries().get(0).path()).isEqualTo("README.md");
        assertThat(result.reasons()).containsExactly("TREE_ENTRY_LIMIT");
    }

    @Test
    void enforcesTreeByteLimitAndPreservesParsedPrefix() throws Exception {
        var readme = json.writeValueAsString(file("README.md", "sample"));
        responses.put(TREE_REQUEST, bytes("{\"sha\":\"" + TREE + "\",\"tree\":[" + readme
                + "],\"padding\":\"" + "p".repeat(GithubClient.MAX_TREE_BYTES) + "\"}"));
        var result = client.tree(REPO, TREE, budget);
        assertThat(result.bytes()).isEqualTo(GithubClient.MAX_TREE_BYTES);
        assertThat(result.entries()).extracting(GithubClient.TreeEntry::path).containsExactly("README.md");
        assertThat(result.reasons()).contains("TREE_BYTE_LIMIT");
    }

    @Test
    void refusesInventoryWithUnexpectedRootSha() throws Exception {
        responses.put(TREE_REQUEST, json.writeValueAsBytes(Map.of("sha", "0".repeat(40), "truncated", false,
                "tree", List.of(file("README.md", "sample")))));
        var report = checks.inspect(REPO, pin, budget);
        assertThat(report.state()).isEqualTo(ScanStatus.State.FAILED);
        assertThat(report.reason()).isEqualTo("INVALID_TREE_RESPONSE");
        assertThat(requests).containsExactly(TREE_REQUEST);
    }

    @Test
    void checksBlobSizeBeforeRequestAndCountsPartialReads() {
        String sha = "b".repeat(40);
        var oversized = new GithubClient.TreeEntry("large", sha, ScanBudget.MAX_FILE_BYTES + 1L,
                GithubClient.EntryKind.FILE);
        assertThatThrownBy(() -> client.blob(REPO, oversized, budget)).hasMessage("FILE_BYTE_LIMIT");
        assertThat(requests).isEmpty();
        responses.put(BASE + "blobs/" + sha, bytes("three"));
        var understated = new GithubClient.TreeEntry("understated", sha, 2, GithubClient.EntryKind.FILE);
        assertThatThrownBy(() -> client.blob(REPO, understated, budget)).hasMessage("BLOB_SIZE_MISMATCH");
        assertThat(budget.blobBytes()).isEqualTo(2);
        var mismatched = new GithubClient.TreeEntry("mismatched", sha, 5, GithubClient.EntryKind.FILE);
        assertThatThrownBy(() -> client.blob(REPO, mismatched, budget)).hasMessage("BLOB_INTEGRITY_MISMATCH");
        assertThat(budget.blobBytes()).isEqualTo(7);
    }

    @Test
    void rejectsFurtherFilesAfterAggregateBudget() throws Exception {
        var file = file("max.txt", "x".repeat(ScanBudget.MAX_FILE_BYTES));
        var entry = new GithubClient.TreeEntry("max.txt", (String) file.get("sha"), ScanBudget.MAX_FILE_BYTES,
                GithubClient.EntryKind.FILE);
        for (int index = 0; index < 8; index++) {
            assertThat(client.blob(REPO, entry, budget)).hasSize(ScanBudget.MAX_FILE_BYTES);
        }
        assertThatThrownBy(() -> client.blob(REPO, entry, budget)).hasMessage("AGGREGATE_BYTE_LIMIT");
        assertThat(requests).hasSize(8);
    }

    @Test
    void enforcesFiftyBlobAttempts() {
        var file = file("small.txt", "x");
        var entry = new GithubClient.TreeEntry("small.txt", (String) file.get("sha"), 1, GithubClient.EntryKind.FILE);
        for (int index = 0; index < 50; index++) {
            client.blob(REPO, entry, budget);
        }
        assertThatThrownBy(() -> client.blob(REPO, entry, budget)).hasMessage("BLOB_ATTEMPT_LIMIT");
        assertThat(requests).hasSize(50);
    }

    @Test
    void malformedWorkflowIsFailedWithoutInventingFinding() throws Exception {
        tree(false, List.of(file(".github/workflows/bad.yml", "jobs: [unterminated")));
        var result = checks.inspect(REPO, pin, budget);
        assertThat(check(result, "workflow-pinning").outcome()).isEqualTo("failed");
        assertThat(check(result, "workflow-pinning").reasonCodes()).containsExactly("INVALID_WORKFLOW");
        assertThat(result.findings()).extracting(ScanResults.Finding::ruleId)
                .containsExactly("README_ABSENT", "TEST_FILES_ABSENT");
    }

    @Test
    void reportsFindingLimitWithoutPersistingExtraMatches() throws Exception {
        String fakeKey = "-----BEGIN PRIVATE KEY-----\n";
        tree(false, List.of(file("README.md", fakeKey.repeat(510)), file("tests/sample.js", "// fixture")));
        var report = checks.inspect(REPO, pin, budget);
        assertThat(report.findings()).hasSize(500);
        assertThat(check(report, "secrets").outcome()).isEqualTo("partial");
        assertThat(check(report, "secrets").reasonCodes()).containsExactly("FINDING_LIMIT");
        assertThat(report.scope().omissions()).containsEntry("FINDING_LIMIT", 1);
    }

    @Test
    void unsafeYamlConstructsYieldNoFinding() {
        assertThat(WorkflowCheck.inspect("!!javax.script.ScriptEngineManager []"))
                .isEqualTo(new WorkflowCheck.Result(0, false));
        assertThat(WorkflowCheck.inspect("""
                jobs:
                  one: &job
                    steps:
                      - uses: example/action@v1
                  two: *job
                """)).isEqualTo(new WorkflowCheck.Result(0, false));
    }

    private Map<String, Object> file(String path, String data) {
        byte[] content = bytes(data);
        String sha = GithubClient.blobSha(content);
        responses.put(BASE + "blobs/" + sha, content);
        return Map.of("path", path, "mode", "100644", "type", "blob", "size", content.length, "sha", sha,
                "url", "https://example.invalid/untrusted");
    }

    private Map<String, Object> entry(String path, String mode, String type) {
        return Map.of("path", path, "mode", mode, "type", type, "sha", TREE);
    }

    private void tree(boolean truncated, List<Map<String, Object>> entries) throws IOException {
        var response = new LinkedHashMap<String, Object>();
        response.put("sha", TREE);
        response.put("tree", entries);
        response.put("truncated", truncated);
        responses.put(TREE_REQUEST, json.writeValueAsBytes(response));
    }

    private String blobUrl(Map<String, Object> entry) {
        return BASE + "blobs/" + entry.get("sha");
    }

    private ScanResults.Check check(ScanResults.Report result, String checkId) {
        return result.checks().stream().filter(check -> check.id().equals(checkId)).findFirst().orElseThrow();
    }

    private static byte[] bytes(String input) {
        return input.getBytes(StandardCharsets.UTF_8);
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {
        try (exchange) {
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}

package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zaxxer.hikari.HikariDataSource;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(named = "DEVGUARD_POSTGRES_TEST", matches = "true")
class PostgresLifecycleTest {
    @Autowired MockMvc api;
    @Autowired ScanStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired HikariDataSource dataSource;
    @MockitoBean GithubClient github;
    @MockitoBean OsvClient osv;

    @Test
    void migratesAndPublishesPartialRejectionAndExpiredOutcomes(CapturedOutput output) throws Exception {
        when(github.verifyPublic(eq("example/public"), any())).thenReturn("main");
        var pin = new GithubClient.Pin("a".repeat(40), "b".repeat(40));
        when(github.pin(eq("example/public"), eq("main"), any())).thenReturn(pin);
        String sentinel = "ghp_" + "S".repeat(36);
        byte[] content = ("synthetic=" + sentinel + "\n").getBytes(StandardCharsets.UTF_8);
        var file = new GithubClient.TreeEntry("README.md", GithubClient.blobSha(content), content.length,
                GithubClient.EntryKind.FILE);
        byte[] lock = ("""
                {"lockfileVersion":3,"packages":{"node_modules/example":{"version":"1.2.3"},
                "node_modules/%s":{"version":"1.2.3"}}}
                """).formatted(sentinel).getBytes(StandardCharsets.UTF_8);
        var manifest = new GithubClient.TreeEntry("package-lock.json", GithubClient.blobSha(lock), lock.length,
                GithubClient.EntryKind.FILE);
        when(github.tree(eq("example/public"), eq(pin.treeSha()), any()))
                .thenReturn(new GithubClient.Inventory(List.of(file, manifest), 2, 100, List.of()));
        when(github.blob(eq("example/public"), eq(manifest), any())).thenReturn(lock);
        when(osv.query(eq(List.of(new DependencyManifests.Coordinate("npm", "example", "1.2.3"))), any()))
                .thenReturn(List.of(new OsvClient.Result(List.of(new OsvClient.Advisory("CVE-2020-1234", null)), List.of())));
        when(github.blob(eq("example/public"), eq(file), any())).thenReturn(content);
        when(github.verifyPublic(eq("example/private"), any())).thenAnswer(invocation -> {
            invocation.<ScanBudget>getArgument(1).nextRequest();
            throw new GithubClient.Failure("REPOSITORY_UNAVAILABLE");
        });

        api.perform(post("/api/v1/scans").contentType("application/json")
                .content("{\"repository\":\"" + "x".repeat(2048) + "\"}"))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.error.code").value("REQUEST_TOO_LARGE"));
        api.perform(post("/api/v1/scans").contentType("application/json")
                .content("{\"repository\":\"https://example.com/a/b\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REPOSITORY"));
        api.perform(get("/api/v1/scans/" + UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("SCAN_NOT_FOUND"));

        String publicPath = submit("https://github.com/Example/Public");
        await(publicPath, ScanStatus.State.PARTIAL);
        api.perform(get(publicPath)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.repository").value("example/public"))
                .andExpect(jsonPath("$.state").value("partial"))
                .andExpect(jsonPath("$.commitSha").value(pin.commitSha()))
                .andExpect(jsonPath("$.reasonCode").value("CHECKS_INCOMPLETE"))
                .andExpect(jsonPath("$.score").value(36));
        UUID partialId = scanId(publicPath);
        assertThat(jdbc.queryForObject("SELECT tree_sha FROM scans WHERE id = ?", String.class, partialId))
                .isEqualTo(pin.treeSha());
        String response = api.perform(get(publicPath + "/results")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.scope.treeComplete").value(true))
                .andExpect(jsonPath("$.findings[0].ruleId").value("GITHUB_TOKEN"))
                .andExpect(jsonPath("$.findings[0].evidence.path").value("package-lock.json"))
                .andExpect(jsonPath("$.findings[0].evidence.line").value(2))
                .andExpect(jsonPath("$.findings[1].ruleId").value("GITHUB_TOKEN"))
                .andExpect(jsonPath("$.findings[1].evidence.path").value("README.md"))
                .andExpect(jsonPath("$.findings[2].ruleId").value("DEPENDENCY_ADVISORY"))
                .andExpect(jsonPath("$.findings[2].severitySource").value("policy_default"))
                .andExpect(jsonPath("$.findings[2].evidence.packageName").value("example"))
                .andExpect(jsonPath("$.findings[2].evidence.advisoryId").value("CVE-2020-1234"))
                .andExpect(jsonPath("$.findings[3].ruleId").value("TEST_FILES_ABSENT"))
                .andExpect(jsonPath("$.scoreBreakdown.value").value(36))
                .andExpect(jsonPath("$.scoreBreakdown.provisional").value(true))
                .andExpect(jsonPath("$.scoreBreakdown.evaluatedWeight").value(70))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(sentinel);
        String exported = api.perform(get(publicPath + "/export").header("Origin", "http://localhost:3000"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json(response, JsonCompareMode.STRICT))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"devguard-" + partialId + ".json\""))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Access-Control-Expose-Headers",
                        org.hamcrest.Matchers.containsString("Content-Disposition")))
                .andReturn().getResponse().getContentAsString();
        assertThat(exported).doesNotContain(sentinel, "synthetic=");
        assertThat(jdbc.queryForList("SELECT evidence::text FROM findings WHERE scan_id = ?", String.class, partialId))
                .hasSize(4).allSatisfy(evidence -> assertThat(evidence).doesNotContain(sentinel));
        assertThat(jdbc.queryForList("SELECT outcome FROM scan_checks WHERE scan_id = ?", String.class, partialId))
                .containsExactlyInAnyOrder("partial", "completed", "completed", "completed", "completed");

        String privatePath = submit("example/private");
        await(privatePath, ScanStatus.State.REJECTED);
        api.perform(get(privatePath)).andExpect(jsonPath("$.state").value("rejected"))
                .andExpect(jsonPath("$.reasonCode").value("REPOSITORY_UNAVAILABLE"))
                .andExpect(jsonPath("$.commitSha").doesNotExist());
        assertSkipped(scanId(privatePath));
        api.perform(get(privatePath + "/results")).andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.state").value("rejected"))
                .andExpect(jsonPath("$.scope.githubRequests").value(1))
                .andExpect(jsonPath("$.findings").isEmpty());

        ScanStatus active = ScanStatus.accept("example/active", Instant.now());
        store.insert(active);
        api.perform(get("/api/v1/scans/" + active.id() + "/results"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("SCAN_IN_PROGRESS"));

        assertThat(store.claim(active.id(), Instant.now())).isTrue();
        var validCheck = new ScanResults.Check("secrets", "completed", List.of(), Map.of(), List.of());
        var invalidFinding = new ScanResults.Finding("1", "missing-check", "README_ABSENT", "low",
                "policy_rule", "", new ScanResults.Evidence(null, null, null));
        var report = new ScanResults.Report(ScanStatus.State.PARTIAL, "CHECKS_INCOMPLETE",
                RepositoryChecks.emptyScope(null), List.of(validCheck), List.of(invalidFinding));
        assertThatThrownBy(() -> store.finishReport(active.id(), Instant.now(), pin, report))
                .isInstanceOf(DataAccessException.class);
        assertThat(store.find(active.id(), Instant.EPOCH).orElseThrow().state()).isEqualTo(ScanStatus.State.RUNNING);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM scan_checks WHERE scan_id = ?", Integer.class, active.id()))
                .isZero();

        ScanStatus abandoned = ScanStatus.accept("example/abandoned", Instant.now().minusSeconds(70));
        store.insert(abandoned);
        assertThat(store.claim(abandoned.id(), abandoned.acceptedAt().plusSeconds(1))).isTrue();
        api.perform(get("/api/v1/scans/" + abandoned.id()))
                .andExpect(jsonPath("$.state").value("failed"))
                .andExpect(jsonPath("$.reasonCode").value("DEADLINE_EXCEEDED"));
        store.finish(abandoned.id(), Instant.now(), ScanStatus.State.PARTIAL,
                "CHECKS_NOT_IMPLEMENTED", true, pin, 2);
        store.expireBatch(Instant.now());
        assertThat(store.find(abandoned.id(), Instant.EPOCH).orElseThrow().state()).isEqualTo(ScanStatus.State.FAILED);
        assertSkipped(abandoned.id());
        assertThat(jdbc.queryForObject("SELECT score FROM scans WHERE id = ?", Integer.class, partialId)).isEqualTo(36);
        assertThat(jdbc.queryForObject("SELECT row_to_json(scans)::text FROM scans WHERE id = ?", String.class, partialId))
                .doesNotContain(sentinel);
        assertThat(jdbc.queryForList("SELECT row_to_json(scan_checks)::text FROM scan_checks WHERE scan_id = ?",
                String.class, partialId)).allSatisfy(check -> assertThat(check).doesNotContain(sentinel));
        assertThat(output.getAll()).doesNotContain(sentinel);
    }

    @Test
    @Transactional
    void historyOrdersAndLimitsPublicTerminalScansEvenBeforeCleanup() throws Exception {
        String repo = "example/history";
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        long seed = UUID.randomUUID().getMostSignificantBits();
        var expected = IntStream.rangeClosed(1, 24).mapToObj(number -> new UUID(seed, number)).toList();
        for (int index = 0; index < expected.size(); index++) {
            // Each pair shares a finish time, so UUID is the only tie-breaker within the pair.
            insertTerminal(expected.get(index), repo, true, now.minusSeconds(24 - index / 2));
        }
        insertTerminal(UUID.randomUUID(), repo, false, now.minusSeconds(1));
        insertTerminal(UUID.randomUUID(), "example/another", true, now.minusSeconds(1));
        insertTerminal(UUID.randomUUID(), repo, true, now.minus(7, ChronoUnit.DAYS));
        store.insert(ScanStatus.accept(repo, now));

        api.perform(get("/api/v1/scans").param("repository", "Example/History"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(10))
                .andExpect(jsonPath("$.items[0].id").value(expected.get(23).toString()))
                .andExpect(jsonPath("$.items[1].id").value(expected.get(22).toString()))
                .andExpect(jsonPath("$.items[9].id").value(expected.get(14).toString()));
        api.perform(get("/api/v1/scans").param("repository", repo).param("limit", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.items[19].id").value(expected.get(4).toString()));
        api.perform(get("/api/v1/scans").param("repository", repo).param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        api.perform(get("/api/v1/scans").param("repository", "example/empty"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @Transactional
    void retentionDeletesOldAndExcessTerminalRowsWithoutRemovingActiveScans() throws Exception {
        String repo = "example/retention";
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        long seed = UUID.randomUUID().getMostSignificantBits();
        for (int count = 1; count <= 23; count++) {
            insertTerminal(new UUID(seed, count), repo, count % 2 == 0, now.minusSeconds(10));
        }
        UUID expired = UUID.randomUUID();
        insertTerminal(expired, "example/aged", true, now.minus(7, ChronoUnit.DAYS));
        var active = ScanStatus.accept(repo, now);
        store.insert(active);

        api.perform(get("/api/v1/scans").param("repository", "example/aged"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        for (String suffix : List.of("", "/results", "/export")) {
            api.perform(get("/api/v1/scans/" + expired + suffix)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("SCAN_NOT_FOUND"));
        }
        store.pruneRepository(repo);
        assertRetained20(repo);
        assertThat(store.find(new UUID(seed, 3), Instant.EPOCH)).isEmpty();
        assertThat(store.find(new UUID(seed, 4), Instant.EPOCH)).isPresent();

        // The scheduled sweep also repairs an overflow left by a missed per-scan prune.
        insertTerminal(new UUID(seed, 24), repo, false, now.minusSeconds(10));
        store.prune(now.minus(7, ChronoUnit.DAYS));
        assertRetained20(repo);
        assertThat(store.find(new UUID(seed, 4), Instant.EPOCH)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM scans WHERE id = ?", Integer.class, expired)).isZero();
        assertThat(store.find(active.id(), Instant.EPOCH).orElseThrow().state()).isEqualTo(ScanStatus.State.ACCEPTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "21", "100", "1.5", "abc"})
    void historyRejectsInvalidLimits(String limit) throws Exception {
        api.perform(get("/api/v1/scans").param("repository", "example/history").param("limit", limit))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    }

    @Test
    void historyRequiresValidRepositoryAndOneLimit() throws Exception {
        api.perform(get("/api/v1/scans")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REPOSITORY"));
        api.perform(get("/api/v1/scans").param("repository", "https://other.example/a/b"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REPOSITORY"));
        api.perform(get("/api/v1/scans").param("repository", "example/history").param("limit", "1", "2"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    }

    @Test
    @Transactional
    void exportRejectsActiveAndUnknownScansWithoutAnAttachment() throws Exception {
        var active = ScanStatus.accept("example/export", Instant.now());
        store.insert(active);
        api.perform(get("/api/v1/scans/" + active.id() + "/export"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("SCAN_IN_PROGRESS"))
                .andExpect(header().doesNotExist("Content-Disposition"));
        assertThat(store.claim(active.id(), Instant.now())).isTrue();
        api.perform(get("/api/v1/scans/" + active.id() + "/export")).andExpect(status().isConflict());
        for (String id : List.of("bad-id", UUID.randomUUID().toString())) {
            api.perform(get("/api/v1/scans/" + id + "/export")).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("SCAN_NOT_FOUND"))
                    .andExpect(header().doesNotExist("Content-Disposition"));
        }
    }

    @Test
    void readinessChecksPostgres() throws Exception {
        api.perform(get("/api/v1/ready")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"status\":\"ready\"}", JsonCompareMode.STRICT));
    }

    @Test
    @Transactional
    void recoverySweepsAbandonedAcceptedAndRunningScansIdempotently() {
        var now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var queued = ScanStatus.accept("example/stranded-accepted", now.minusSeconds(61));
        var running = ScanStatus.accept("example/stranded-running", now.minusSeconds(61));
        var fresh = ScanStatus.accept("example/not-expired", now);
        store.insert(queued);
        store.insert(running);
        store.insert(fresh);
        assertThat(store.claim(running.id(), running.acceptedAt())).isTrue();

        store.expireBatch(now);
        store.expireBatch(now.plusSeconds(1));
        for (ScanStatus abandoned : List.of(queued, running)) {
            var recovered = store.find(abandoned.id(), Instant.EPOCH).orElseThrow();
            assertThat(recovered.state()).isEqualTo(ScanStatus.State.FAILED);
            assertThat(recovered.reasonCode()).isEqualTo("DEADLINE_EXCEEDED");
            assertThat(recovered.finishedAt()).isEqualTo(now);
            assertSkipped(abandoned.id());
        }
        assertThat(store.find(fresh.id(), Instant.EPOCH).orElseThrow().state()).isEqualTo(ScanStatus.State.ACCEPTED);
    }

    @Test
    void databaseDriverBoundsReadsWhenThePeerStopsResponding() throws Exception {
        var properties = new Properties();
        properties.putAll(dataSource.getDataSourceProperties());
        assertThat(properties.getProperty("connectTimeout")).isEqualTo("2");
        assertThat(properties.getProperty("socketTimeout")).isEqualTo("3");
        assertThat(jdbc.queryForObject("SHOW statement_timeout", String.class)).isEqualTo("2s");

        properties.setProperty("user", "test");
        properties.setProperty("sslmode", "disable");
        properties.setProperty("gssEncMode", "disable");
        var connector = Executors.newSingleThreadExecutor();
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5_000);
            String url = "jdbc:postgresql://127.0.0.1:" + listener.getLocalPort() + "/test";
            var connection = connector.submit(() -> DriverManager.getConnection(url, properties));
            try (var peer = listener.accept()) {
                assertThat(peer.isConnected()).isTrue();
                assertThatThrownBy(() -> connection.get(8, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(SQLException.class)
                        .hasRootCauseInstanceOf(SocketTimeoutException.class);
            }
        } finally {
            connector.shutdownNow();
        }
    }

    private void insertTerminal(UUID id, String repository, boolean verified, Instant finished) {
        jdbc.update("""
                INSERT INTO scans (id, repository_key, public_verified, state, accepted_at, deadline_at, finished_at,
                                   ruleset_version, policy_version)
                VALUES (?, ?, ?, 'failed', ?, ?, ?, '2', '1')
                """, id, repository, verified, Timestamp.from(finished.minusSeconds(1)),
                Timestamp.from(finished.plusSeconds(59)), Timestamp.from(finished));
    }

    private void assertRetained20(String repository) {
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM scans WHERE repository_key = ? AND finished_at IS NOT NULL
                """, Integer.class, repository)).isEqualTo(20);
    }

    private String submit(String repository) throws Exception {
        return api.perform(post("/api/v1/scans").contentType("application/json")
                        .content("{\"repository\":\"" + repository + "\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("accepted"))
                .andReturn().getResponse().getHeader("Location");
    }

    private void await(String path, ScanStatus.State expected) throws InterruptedException {
        long timeout = System.nanoTime() + 5_000_000_000L;
        ScanStatus.State state;
        do {
            state = store.find(scanId(path), Instant.EPOCH).orElseThrow().state();
            if (state.terminal()) {
                break;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < timeout);
        assertThat(state).isEqualTo(expected);
    }

    private void assertSkipped(UUID id) {
        assertThat(jdbc.queryForList("SELECT outcome FROM scan_checks WHERE scan_id = ?", String.class, id))
                .containsExactly("skipped", "skipped", "skipped", "skipped", "skipped");
    }

    private UUID scanId(String path) {
        return UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
    }
}

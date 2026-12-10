package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(named = "DEVGUARD_POSTGRES_TEST", matches = "true")
class PostgresLifecycleTest {
    @Autowired MockMvc api;
    @Autowired ScanStore store;
    @Autowired JdbcTemplate jdbc;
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
        when(github.verifyPublic(eq("example/private"), any()))
                .thenThrow(new GithubClient.Failure("REPOSITORY_UNAVAILABLE"));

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
                "CHECKS_NOT_IMPLEMENTED", true, pin);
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

package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "DEVGUARD_POSTGRES_TEST", matches = "true")
class PostgresLifecycleTest {
    @Autowired MockMvc api;
    @Autowired ScanStore store;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean GithubClient github;

    @Test
    void migratesAndPublishesPartialRejectionAndExpiredOutcomes() throws Exception {
        when(github.verifyPublic(eq("example/public"), any())).thenReturn("main");
        var pin = new GithubClient.Pin("a".repeat(40), "b".repeat(40));
        when(github.pin(eq("example/public"), eq("main"), any())).thenReturn(pin);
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
                .andExpect(jsonPath("$.reasonCode").value("CHECKS_NOT_IMPLEMENTED"))
                .andExpect(jsonPath("$.score").doesNotExist());
        UUID partialId = scanId(publicPath);
        assertThat(jdbc.queryForObject("SELECT tree_sha FROM scans WHERE id = ?", String.class, partialId))
                .isEqualTo(pin.treeSha());
        assertSkipped(partialId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM findings WHERE scan_id = ?", Integer.class, partialId))
                .isZero();

        String privatePath = submit("example/private");
        await(privatePath, ScanStatus.State.REJECTED);
        api.perform(get(privatePath)).andExpect(jsonPath("$.state").value("rejected"))
                .andExpect(jsonPath("$.reasonCode").value("REPOSITORY_UNAVAILABLE"))
                .andExpect(jsonPath("$.commitSha").doesNotExist());
        assertSkipped(scanId(privatePath));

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

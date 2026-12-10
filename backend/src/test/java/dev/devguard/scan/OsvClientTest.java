package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OsvClientTest {
    private final List<DependencyManifests.Coordinate> batch = List.of(
            new DependencyManifests.Coordinate("Maven", "org.example:demo", "1.0"),
            new DependencyManifests.Coordinate("npm", "fixture", "2.1.0"));
    private final AtomicInteger requests = new AtomicInteger();
    private final ScanBudget budget = new ScanBudget(Duration.ofSeconds(60), System::nanoTime);
    private HttpServer server;
    private OsvClient client;
    private volatile String response = "{\"results\":[{},{}]}";
    private volatile int status = 200;
    private volatile int delay;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/querybatch", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                exchange.getResponseHeaders().set("Location", "/querybatch");
                byte[] bytes = DependencyManifestsTest.bytes(response);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = new OsvClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/querybatch"),
                new ObjectMapper());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void validatesPositionAndKeepsValidIdsInPartialRows() {
        response = """
                {"results":[{},{"vulns":[{"id":"CVE-2024-1111","modified":"2024-01-01T00:00:00Z"},
                {"id":"<invalid>"},{"id":"CVE-2024-1111"}],"next_page_token":"opaque"}]}
                """;
        var result = client.query(batch, budget);
        assertThat(result.get(0).advisories()).isEmpty();
        assertThat(result.get(0).gaps()).isEmpty();
        assertThat(result.get(1).advisories()).extracting(OsvClient.Advisory::id).containsExactly("CVE-2024-1111");
        assertThat(result.get(1).gaps()).containsExactly("OSV_INVALID_RESPONSE", "OSV_PAGINATION_UNFOLLOWED");
    }

    @Test
    void rejectsUnexpectedCardinality() {
        response = "{\"results\":[{\"vulns\":[{\"id\":\"CVE-2024-1111\"}]}]}";
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_INVALID_RESPONSE");
    }

    @Test
    void reportsTimeoutWithinBudget() {
        delay = 600;
        ScanBudget shortBudget = new ScanBudget(Duration.ofMillis(5150), () -> 0);
        assertThatThrownBy(() -> client.query(batch, shortBudget)).hasMessage("OSV_TIMEOUT");
    }

    @Test
    void boundsResponsesAndNeverFollowsRedirects() {
        response = "x".repeat(OsvClient.MAX_RESPONSE_BYTES + 1);
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_RESPONSE_LIMIT");
        status = 302;
        response = "{}";
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_UNAVAILABLE");
        assertThat(requests.get()).isEqualTo(2);
    }

    @Test
    void reportsUnavailableAndRateLimitedResponses() {
        status = 503;
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_UNAVAILABLE");
        status = 429;
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_RATE_LIMIT");
    }

    @Test
    void capsBatchesAndSharesTheScanDeadline() {
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(client.query(batch, budget)).hasSize(2);
        }
        assertThatThrownBy(() -> client.query(batch, budget)).hasMessage("OSV_REQUEST_LIMIT");
        assertThatThrownBy(() -> client.query(batch, new ScanBudget(Duration.ofSeconds(5), () -> 0)))
                .hasMessage("DEADLINE_EXCEEDED");
        assertThat(requests.get()).isEqualTo(5);
    }
}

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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GithubClientTest {
    private static final String COMMIT = "1".repeat(40);
    private static final String TREE = "a".repeat(40);
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final Clock clock = Clock.systemUTC();
    private final Admission admission = new Admission(clock);
    private final ScanBudget budget = new ScanBudget(Duration.ofSeconds(60), System::nanoTime);
    private HttpServer server;
    private GithubClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().getRawPath());
            switch (exchange.getRequestURI().getPath()) {
                case "/repos/example/public" -> send(exchange, 200,
                        "{\"visibility\":\"public\",\"private\":false,\"default_branch\":\"release/stable\"}");
                case "/repos/example/public/commits/heads/release/stable" -> send(exchange, 200,
                        "{\"sha\":\"%s\",\"commit\":{\"tree\":{\"sha\":\"%s\"}}}".formatted(COMMIT, TREE));
                case "/repos/example/private" -> send(exchange, 200, "{\"visibility\":\"private\",\"private\":true}");
                case "/repos/example/redirect" -> {
                    exchange.getResponseHeaders().set("Location", "/repos/example/public");
                    send(exchange, 302, "{}");
                }
                case "/repos/example/oversized" -> send(exchange, 200, "x".repeat(262_145));
                case "/repos/example/rate-limited" -> {
                    exchange.getResponseHeaders().set("Retry-After", "10");
                    send(exchange, 429, "{}");
                }
                default -> send(exchange, 404, "{}");
            }
        });
        server.start();
        client = new GithubClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "",
                new ObjectMapper(), admission, clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void verifiesPublicAndResolvesEncodedBranchToCommitAndTree() {
        String branch = client.verifyPublic("example/public", budget);
        assertThat(client.pin("example/public", branch, budget)).isEqualTo(new GithubClient.Pin(COMMIT, TREE));
        assertThat(requests).containsExactly("/repos/example/public",
                "/repos/example/public/commits/heads%2Frelease%2Fstable");
    }

    @Test
    void privateAndMissingShareAReasonWithoutContentRequests() {
        for (String repository : List.of("private", "missing")) {
            assertThatThrownBy(() -> client.verifyPublic("example/" + repository, budget))
                    .hasMessage("REPOSITORY_UNAVAILABLE");
        }
        assertThat(requests).containsExactly("/repos/example/private", "/repos/example/missing");
    }

    @Test
    void redirectsAreNeverFollowed() {
        assertThatThrownBy(() -> client.verifyPublic("example/redirect", budget)).hasMessage("GITHUB_UNAVAILABLE");
        assertThat(requests).containsExactly("/repos/example/redirect");
    }

    @Test
    void oversizedResponseStopsAtBodyLimit() {
        assertThatThrownBy(() -> client.verifyPublic("example/oversized", budget)).hasMessage("LIMIT_REACHED");
    }

    @Test
    void providerRateLimitPausesNewSubmissions() {
        assertThatThrownBy(() -> client.verifyPublic("example/rate-limited", budget)).hasMessage("PROVIDER_COOLDOWN");
        assertThatThrownBy(() -> client.verifyPublic("example/public", budget)).hasMessage("PROVIDER_COOLDOWN");
        assertThat(requests).containsExactly("/repos/example/rate-limited");
        assertThatThrownBy(admission::submit)
                .isInstanceOfSatisfying(ApiError.class, error -> assertThat(error.retryAfter).isPositive());
    }

    private static void send(HttpExchange exchange, int code, String response) throws IOException {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}

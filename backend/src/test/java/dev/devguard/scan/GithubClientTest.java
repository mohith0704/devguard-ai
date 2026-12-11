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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GithubClientTest {
    private static final String COMMIT = "1".repeat(40);
    private static final String TREE = "a".repeat(40);
    private static final String BODY_SENTINEL = "synthetic-upstream-body";
    private final CountDownLatch releaseSlowResponse = new CountDownLatch(1);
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
            switch (exchange.getRequestURI().getRawPath()) {
                case "/repos/example/main" -> send(exchange, 200,
                        "{\"visibility\":\"public\",\"private\":false,\"default_branch\":\"main\"}");
                case "/repos/example/main/branches/main", "/repos/example/public/branches/release%2Fstable" -> send(exchange, 200,
                        branchResponse(COMMIT, TREE));
                case "/repos/example/public" -> send(exchange, 200,
                        "{\"visibility\":\"public\",\"private\":false,\"default_branch\":\"release/stable\"}");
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
                case "/repos/example/primary-limit" -> {
                    exchange.getResponseHeaders().set("X-RateLimit-Remaining", "0");
                    exchange.getResponseHeaders().set("X-RateLimit-Reset", "malformed");
                    send(exchange, 403, BODY_SENTINEL);
                }
                case "/repos/example/secondary-limit" -> {
                    exchange.getResponseHeaders().set("Retry-After", "15");
                    send(exchange, 403, BODY_SENTINEL);
                }
                case "/repos/example/bad-json" -> send(exchange, 200, "{} " + BODY_SENTINEL);
                case "/repos/example/bad-visibility" -> send(exchange, 200, "{\"private\":false}");
                case "/repos/example/main/branches/bad-commit" -> send(exchange, 200, branchResponse("short", TREE));
                case "/repos/example/main/branches/numeric-commit" -> send(exchange, 200,
                        branchResponse(COMMIT, TREE).replace("\"" + COMMIT + "\"", COMMIT));
                case "/repos/example/main/branches/bad-tree" -> send(exchange, 200, branchResponse(COMMIT, "short"));
                case "/repos/example/main/branches/empty" -> send(exchange, 409, BODY_SENTINEL);
                case "/repos/example/main/branches/forbidden" -> send(exchange, 403, BODY_SENTINEL);
                case "/repos/example/main/branches/server-error" -> send(exchange, 502, BODY_SENTINEL);
                case "/repos/example/slow" -> {
                    try (exchange) {
                        exchange.sendResponseHeaders(200, 0);
                        try {
                            releaseSlowResponse.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                default -> send(exchange, 404, BODY_SENTINEL);
            }
        });
        server.start();
        client = new GithubClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "",
                new ObjectMapper(), admission, clock);
    }

    @AfterEach
    void stop() {
        releaseSlowResponse.countDown();
        server.stop(0);
    }

    @Test
    void resolvesDefaultMainThroughTheBranchEndpoint() {
        String branch = client.verifyPublic("example/main", budget);
        assertThat(client.pin("example/main", branch, budget)).isEqualTo(new GithubClient.Pin(COMMIT, TREE));
        assertThat(requests).containsExactly("/repos/example/main", "/repos/example/main/branches/main");
        assertThat(budget.requests()).isEqualTo(2);
    }

    @Test
    void verifiesPublicAndResolvesEncodedBranchToCommitAndTree() {
        String branch = client.verifyPublic("example/public", budget);
        assertThat(client.pin("example/public", branch, budget)).isEqualTo(new GithubClient.Pin(COMMIT, TREE));
        assertThat(requests).containsExactly("/repos/example/public",
                "/repos/example/public/branches/release%2Fstable");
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
        assertThatThrownBy(() -> client.verifyPublic("example/redirect", budget)).hasMessage("GITHUB_HTTP_ERROR");
        assertThat(requests).containsExactly("/repos/example/redirect");
    }

    @Test
    void oversizedResponseStopsAtBodyLimit() {
        assertThatThrownBy(() -> client.verifyPublic("example/oversized", budget)).hasMessage("LIMIT_REACHED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rate-limited", "primary-limit", "secondary-limit"})
    void providerRateLimitPausesNewSubmissions(String repository) {
        assertThatThrownBy(() -> client.verifyPublic("example/" + repository, budget))
                .hasMessage("PROVIDER_COOLDOWN").hasNoCause();
        assertThatThrownBy(() -> client.verifyPublic("example/public", budget)).hasMessage("PROVIDER_COOLDOWN");
        assertThat(requests).containsExactly("/repos/example/" + repository);
        assertThatThrownBy(admission::submit)
                .isInstanceOfSatisfying(ApiError.class, error -> assertThat(error.retryAfter).isPositive());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "empty", "forbidden", "server-error"})
    void missingBranchAndOtherHttpErrorsDoNotRejectTheVerifiedRepository(String branch) {
        assertThat(client.verifyPublic("example/main", budget)).isEqualTo("main");
        assertThatThrownBy(() -> client.pin("example/main", branch, budget))
                .hasMessage("GITHUB_HTTP_ERROR").hasNoCause();
        assertThat(budget.requests()).isEqualTo(2);
        assertThat(admission.providerCoolingDown()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad-json", "bad-visibility"})
    void rejectsMalformedMetadata(String repository) {
        assertThatThrownBy(() -> client.verifyPublic("example/" + repository, budget))
                .hasMessage("GITHUB_INVALID_RESPONSE").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad-commit", "bad-tree", "numeric-commit"})
    void rejectsInvalidPinnedHashes(String branch) {
        assertThatThrownBy(() -> client.pin("example/main", branch, budget))
                .hasMessage("GITHUB_INVALID_RESPONSE");
    }

    @Test
    void aStalledResponseBodyTimesOutBeforeTheScanDeadline() {
        assertThatThrownBy(() -> client.verifyPublic("example/slow", budget))
                .hasMessage("GITHUB_TIMEOUT").hasNoCause();
        assertThat(budget.requests()).isEqualTo(1);
        assertThat(budget.workExpired()).isFalse();
    }

    private static String branchResponse(String commit, String tree) {
        return "{\"commit\":{\"sha\":\"%s\",\"commit\":{\"tree\":{\"sha\":\"%s\"}}}}".formatted(commit, tree);
    }

    private static void send(HttpExchange exchange, int code, String response) throws IOException {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}

package dev.devguard.scan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class GithubClient {
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI origin;
    private final String token;
    private final ObjectMapper json;
    private final Admission admission;
    private final Clock clock;

    @Autowired
    GithubClient(@Value("${devguard.github-token}") String token, ObjectMapper json,
                 Admission admission, Clock clock) {
        this(URI.create("https://api.github.com"), token, json, admission, clock);
    }

    GithubClient(URI origin, String token, ObjectMapper json, Admission admission, Clock clock) {
        this.origin = origin;
        this.token = token;
        this.json = json;
        this.admission = admission;
        this.clock = clock;
    }

    String verifyPublic(String slug, ScanBudget budget) {
        JsonNode metadata = request("/repos/" + slug, budget);
        JsonNode privacy = metadata.path("private");
        if (!"public".equals(metadata.path("visibility").textValue())
                || !privacy.isBoolean() || privacy.booleanValue()) {
            throw new Failure("REPOSITORY_UNAVAILABLE");
        }
        String branch = metadata.path("default_branch").textValue();
        if (branch == null || branch.isBlank() || branch.length() > 255) {
            throw new Failure("REPOSITORY_UNAVAILABLE");
        }
        return branch;
    }

    Pin pin(String slug, String defaultBranch, ScanBudget budget) {
        String ref = URLEncoder.encode("heads/" + defaultBranch, StandardCharsets.UTF_8).replace("+", "%20");
        JsonNode commit = request("/repos/" + slug + "/commits/" + ref, budget);
        String commitSha = commit.path("sha").asText("");
        String treeSha = commit.path("commit").path("tree").path("sha").asText("");
        if (!SHA.matcher(commitSha).matches() || !SHA.matcher(treeSha).matches()) {
            throw new Failure("GITHUB_UNAVAILABLE");
        }
        return new Pin(commitSha, treeSha);
    }

    private JsonNode request(String path, ScanBudget budget) {
        Duration timeout = budget.nextRequest();
        var builder = HttpRequest.newBuilder(origin.resolve(path)).timeout(timeout)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28").GET();
        if (!token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        var future = http.sendAsync(builder.build(), info -> new LimitedBody());
        try {
            var response = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            int status = response.statusCode();
            boolean exhausted = response.headers().firstValue("X-RateLimit-Remaining").orElse("").equals("0");
            if (status == 429 || exhausted || status == 403 && response.headers().firstValue("Retry-After").isPresent()) {
                Instant now = clock.instant();
                Instant reset = response.headers().firstValueAsLong("X-RateLimit-Reset")
                        .stream().mapToObj(Instant::ofEpochSecond).findFirst().orElse(now);
                Instant retry = now.plusSeconds(response.headers().firstValueAsLong("Retry-After").orElse(60));
                admission.coolDown(reset.isAfter(retry) ? reset : retry);
                if (status != 200) {
                    throw new Failure("PROVIDER_COOLDOWN");
                }
            }
            if (status == 404 || status == 403 || status == 409) {
                throw new Failure("REPOSITORY_UNAVAILABLE");
            }
            if (status != 200) {
                throw new Failure("GITHUB_UNAVAILABLE");
            }
            JsonNode body = json.readTree(response.body());
            if (body == null || !body.isObject()) {
                throw new Failure("GITHUB_UNAVAILABLE");
            }
            if (budget.workExpired()) {
                throw new Failure("DEADLINE_EXCEEDED");
            }
            return body;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure("GITHUB_UNAVAILABLE");
        } catch (ExecutionException | TimeoutException | IOException | java.time.DateTimeException
                 | IllegalArgumentException exception) {
            if (exception instanceof ExecutionException && exception.getCause() instanceof ResponseTooLarge) {
                throw new Failure("LIMIT_REACHED");
            }
            throw new Failure(budget.workExpired() ? "DEADLINE_EXCEEDED" : "GITHUB_UNAVAILABLE");
        } finally {
            future.cancel(true);
        }
    }

    record Pin(String commitSha, String treeSha) {}

    static final class Failure extends RuntimeException {
        final String reason;

        Failure(String reason) {
            super(reason);
            this.reason = reason;
        }
    }

    private static final class ResponseTooLarge extends IOException {}

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long received;

        @Override
        public java.util.concurrent.CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                received += buffer.remaining();
            }
            if (received > MAX_RESPONSE_BYTES) {
                subscription.cancel();
                delegate.onError(new ResponseTooLarge());
                return;
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }
}

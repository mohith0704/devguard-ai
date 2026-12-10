package dev.devguard.scan;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class OsvClient {
    static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final Pattern ADVISORY_ID = Pattern.compile("[A-Z][A-Z0-9]*(?:[-:][A-Za-z0-9]+)+");
    private static final ObjectReader RESPONSE = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12).maxStringLength(4096).build())
            .build()).readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final URI endpoint;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    OsvClient(ObjectMapper json) {
        this(URI.create("https://api.osv.dev/v1/querybatch"), json);
    }

    OsvClient(URI endpoint, ObjectMapper json) {
        this.endpoint = endpoint;
        this.json = json;
    }

    record Advisory(String id, Instant modified) {}
    record Result(List<Advisory> advisories, List<String> gaps) {}

    List<Result> query(List<DependencyManifests.Coordinate> packages, ScanBudget budget) {
        if (packages.isEmpty() || packages.size() > ScanBudget.OSV_BATCH_SIZE) {
            throw new IllegalArgumentException("Invalid OSV batch size");
        }
        byte[] payload;
        try {
            var queries = packages.stream().map(pkg -> Map.of(
                    "package", Map.of("ecosystem", pkg.ecosystem(), "name", pkg.name()), "version", pkg.version())).toList();
            payload = json.writeValueAsBytes(Map.of("queries", queries));
        } catch (IOException invalid) {
            throw new GithubClient.Failure("OSV_INVALID_REQUEST");
        }
        if (payload.length > MAX_REQUEST_BYTES) {
            throw new GithubClient.Failure("OSV_REQUEST_SIZE_LIMIT");
        }

        Duration timeout = budget.nextOsvRequest();
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .header("Accept-Encoding", "identity").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
        var body = new BoundedBody(MAX_RESPONSE_BYTES, false, null);
        var future = http.sendAsync(request, response -> response.statusCode() == 200
                ? body : new BoundedBody(0, true, null));
        try {
            var response = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (response.statusCode() == 429) {
                throw new GithubClient.Failure("OSV_RATE_LIMIT");
            }
            if (response.statusCode() != 200
                    || !"identity".equalsIgnoreCase(response.headers().firstValue("Content-Encoding").orElse("identity"))) {
                throw new GithubClient.Failure("OSV_UNAVAILABLE");
            }
            return decode(response.body().bytes(), packages.size(), budget);
        } catch (TimeoutException timeoutFailure) {
            throw new GithubClient.Failure(budget.workExpired() ? "DEADLINE_EXCEEDED" : "OSV_TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new GithubClient.Failure("OSV_UNAVAILABLE");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof BoundedBody.ResponseTooLarge) {
                throw new GithubClient.Failure("OSV_RESPONSE_LIMIT");
            }
            if (failure.getCause() instanceof java.net.http.HttpTimeoutException) {
                throw new GithubClient.Failure(budget.workExpired() ? "DEADLINE_EXCEEDED" : "OSV_TIMEOUT");
            }
            throw new GithubClient.Failure("OSV_UNAVAILABLE");
        } finally {
            body.stop();
            future.cancel(true);
        }
    }

    private List<Result> decode(byte[] bytes, int expected, ScanBudget budget) {
        try {
            var root = RESPONSE.<JsonNode>readValue(bytes);
            JsonNode results = root == null ? null : root.path("results");
            if (results == null || !results.isArray() || results.size() != expected) {
                throw new GithubClient.Failure("OSV_INVALID_RESPONSE");
            }
            List<Result> mapped = new ArrayList<>(expected);
            for (JsonNode result : results) {
                if (budget.workExpired()) {
                    mapped.add(new Result(List.of(), List.of("DEADLINE_EXCEEDED")));
                } else {
                    mapped.add(decodeResult(result));
                }
            }
            return mapped;
        } catch (IOException invalid) {
            throw new GithubClient.Failure("OSV_INVALID_RESPONSE");
        }
    }

    private Result decodeResult(JsonNode result) {
        if (!result.isObject() || result.has("vulns") && !result.path("vulns").isArray()
                || !result.isEmpty() && !result.has("vulns") && !result.has("next_page_token")) {
            return new Result(List.of(), List.of("OSV_INVALID_RESPONSE"));
        }
        Map<String, Advisory> advisories = new LinkedHashMap<>();
        boolean invalid = false;
        for (JsonNode item : result.path("vulns")) {
            String id = item.path("id").asText("");
            if (id.length() > 96 || !ADVISORY_ID.matcher(id).matches() || SecretSignatures.containsSignature(id)) {
                invalid = true;
                continue;
            }
            Instant modified = null;
            if (item.has("modified")) {
                try {
                    modified = Instant.parse(item.path("modified").asText(""));
                } catch (java.time.DateTimeException badTimestamp) {
                    invalid = true;
                }
            }
            advisories.putIfAbsent(id, new Advisory(id, modified));
        }
        var gaps = new ArrayList<String>();
        if (invalid) {
            gaps.add("OSV_INVALID_RESPONSE");
        }
        if (result.has("next_page_token") && !"".equals(result.path("next_page_token").textValue())) {
            gaps.add("OSV_PAGINATION_UNFOLLOWED");
        }
        return new Result(List.copyOf(advisories.values()), List.copyOf(gaps));
    }
}

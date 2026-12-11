package dev.devguard.scan;

import com.fasterxml.jackson.core.JsonFactory;
import dev.devguard.scan.BoundedBody.Body;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class GithubClient {
    static final int MAX_TREE_BYTES = 4 * 1024 * 1024;
    static final int MAX_TREE_ENTRIES = 5000;
    private static final JsonFactory TREE_JSON = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12)
                    .maxStringLength(4096).maxNumberLength(20).build()).build();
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
        JsonNode metadata;
        try {
            metadata = request("/repos/" + slug, budget);
        } catch (Failure failure) {
            if (failure.httpStatus == 404) {
                throw new Failure("REPOSITORY_UNAVAILABLE");
            }
            throw failure;
        }
        JsonNode privacy = metadata.path("private");
        String visibility = metadata.path("visibility").textValue();
        if (privacy.booleanValue() || "private".equals(visibility) || "internal".equals(visibility)) {
            throw new Failure("REPOSITORY_UNAVAILABLE");
        }
        String branch = metadata.path("default_branch").textValue();
        if (!"public".equals(visibility) || !privacy.isBoolean() || branch == null || branch.isBlank()
                || branch.length() > 255 || branch.equals(".") || branch.equals("..")
                || branch.chars().anyMatch(Character::isISOControl)) {
            throw new Failure("GITHUB_INVALID_RESPONSE");
        }
        return branch;
    }

    Pin pin(String slug, String defaultBranch, ScanBudget budget) {
        // The branch endpoint selects a branch even when a tag has the same name.
        String ref = URLEncoder.encode(defaultBranch, StandardCharsets.UTF_8).replace("+", "%20");
        JsonNode commit = request("/repos/" + slug + "/branches/" + ref, budget).path("commit");
        String commitSha = commit.path("sha").textValue();
        String treeSha = commit.path("commit").path("tree").path("sha").textValue();
        if (!validSha(commitSha) || !validSha(treeSha)) {
            throw new Failure("GITHUB_INVALID_RESPONSE");
        }
        return new Pin(commitSha, treeSha);
    }

    Inventory tree(String slug, String sha, ScanBudget budget) {
        requireSha(sha);
        Body body = fetch("/repos/" + slug + "/git/trees/" + sha + "?recursive=1", budget,
                "application/vnd.github+json", MAX_TREE_BYTES, true, null);
        Set<String> reasons = new LinkedHashSet<>();
        if (body.truncated()) {
            reasons.add("TREE_BYTE_LIMIT");
        }
        List<TreeEntry> entries = new ArrayList<>();
        Set<String> paths = new LinkedHashSet<>();
        boolean sawTree = false;
        boolean sawTruncated = false;
        int inspected = 0;
        String reportedSha = null;
        try (var parser = TREE_JSON.createParser(body.bytes())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException();
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (field.equals("sha") && value == JsonToken.VALUE_STRING) {
                    reportedSha = parser.getText();
                } else if (field.equals("truncated") && value != null && value.isBoolean()) {
                    sawTruncated = true;
                    if (value == JsonToken.VALUE_TRUE) {
                        reasons.add("GITHUB_TREE_TRUNCATED");
                    }
                } else if (field.equals("tree") && value == JsonToken.START_ARRAY) {
                    sawTree = true;
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        if (parser.currentToken() == null) {
                            throw new IOException();
                        }
                        if (inspected == MAX_TREE_ENTRIES) {
                            reasons.add("TREE_ENTRY_LIMIT");
                            break;
                        }
                        if (budget.workExpired()) {
                            reasons.add("DEADLINE_EXCEEDED");
                            break;
                        }
                        inspected++;
                        JsonNode entry = json.readTree(parser);
                        TreeEntry candidate = parseEntry(entry);
                        if (candidate == null || !paths.add(candidate.path())) {
                            reasons.add("INVALID_TREE_ENTRY");
                        } else {
                            entries.add(candidate);
                        }
                    }
                    if (reasons.contains("TREE_ENTRY_LIMIT") || reasons.contains("DEADLINE_EXCEEDED")) {
                        break;
                    }
                } else {
                    parser.skipChildren();
                }
            }
            if (reasons.isEmpty() && (!sawTree || !sawTruncated || parser.currentToken() != JsonToken.END_OBJECT
                    || parser.nextToken() != null)) {
                reasons.add("INVALID_TREE_RESPONSE");
            }
        } catch (IOException invalid) {
            if (!body.truncated()) {
                reasons.add("INVALID_TREE_RESPONSE");
            }
        }
        if (!sha.equals(reportedSha) || !sawTree) {
            throw new Failure(body.truncated() ? "TREE_BYTE_LIMIT" : "INVALID_TREE_RESPONSE");
        }
        return new Inventory(List.copyOf(entries), inspected, body.bytes().length, List.copyOf(reasons));
    }

    private TreeEntry parseEntry(JsonNode entry) {
        String path = entry.path("path").asText("");
        String sha = entry.path("sha").asText("");
        String mode = entry.path("mode").asText("");
        String type = entry.path("type").asText("");
        JsonNode size = entry.path("size");
        if (!entry.path("path").isTextual() || !validGitPath(path)
                || !entry.path("sha").isTextual() || !SHA.matcher(sha).matches()) {
            return null;
        }
        return switch (mode) {
            case "100644", "100755" -> type.equals("blob") && size.isIntegralNumber()
                    && size.canConvertToLong() && size.longValue() >= 0
                    ? new TreeEntry(path, sha, size.longValue(), EntryKind.FILE) : null;
            case "040000" -> type.equals("tree") ? new TreeEntry(path, sha, 0, EntryKind.DIRECTORY) : null;
            case "120000" -> type.equals("blob") ? new TreeEntry(path, sha, 0, EntryKind.SYMLINK) : null;
            case "160000" -> type.equals("commit") ? new TreeEntry(path, sha, 0, EntryKind.GITLINK) : null;
            default -> null;
        };
    }

    private boolean validGitPath(String path) {
        if (path.isBlank() || path.length() > 1024 || path.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    byte[] blob(String slug, TreeEntry entry, ScanBudget budget) {
        requireSha(entry.sha());
        if (entry.kind() != EntryKind.FILE || entry.size() < 0 || entry.size() > ScanBudget.MAX_FILE_BYTES) {
            throw new Failure("FILE_BYTE_LIMIT");
        }
        if (entry.size() > budget.remainingBlobBytes()) {
            throw new Failure("AGGREGATE_BYTE_LIMIT");
        }
        requireProviderAvailable();
        budget.beginBlob();
        int responseLimit = (int) entry.size();
        byte[] bytes = fetch("/repos/" + slug + "/git/blobs/" + entry.sha(), budget,
                "application/vnd.github.raw+json", responseLimit, false, budget::countBlobBytes).bytes();
        if (bytes.length != entry.size() || !entry.sha().equals(blobSha(bytes))) {
            throw new Failure("BLOB_INTEGRITY_MISMATCH");
        }
        return bytes;
    }

    static String blobSha(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean validSha(String sha) {
        return sha != null && SHA.matcher(sha).matches();
    }

    private void requireSha(String sha) {
        if (!validSha(sha)) {
            throw new Failure("GITHUB_UNAVAILABLE");
        }
    }

    private JsonNode request(String path, ScanBudget budget) {
        Body response = fetch(path, budget, "application/vnd.github+json", MAX_RESPONSE_BYTES, false, null);
        try {
            JsonNode body = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(response.bytes());
            if (body == null || !body.isObject()) {
                throw new Failure("GITHUB_INVALID_RESPONSE");
            }
            return body;
        } catch (IOException invalid) {
            throw new Failure("GITHUB_INVALID_RESPONSE");
        }
    }

    private void requireProviderAvailable() {
        if (admission.providerCoolingDown()) {
            throw new Failure("PROVIDER_COOLDOWN");
        }
    }

    private Body fetch(String path, ScanBudget budget, String mediaType, int limit,
                       boolean keepPrefix, IntConsumer countBytes) {
        requireProviderAvailable();
        Duration timeout = budget.nextRequest();
        HttpRequest request;
        try {
            var builder = HttpRequest.newBuilder(origin.resolve(path)).timeout(timeout)
                    .header("Accept", mediaType)
                    .header("Accept-Encoding", "identity")
                    .header("X-GitHub-Api-Version", "2022-11-28").GET();
            if (!token.isBlank()) {
                builder.header("Authorization", "Bearer " + token);
            }
            request = builder.build();
        } catch (IllegalArgumentException invalidRequest) {
            throw new Failure("GITHUB_UNAVAILABLE");
        }

        var subscriber = new BoundedBody(limit, keepPrefix, countBytes);
        var future = http.sendAsync(request, info -> {
            int status = info.statusCode();
            var headers = info.headers();
            boolean exhausted = headers.firstValue("X-RateLimit-Remaining").orElse("").equals("0");
            if (status == 429 || (status == 200 || status == 403) && exhausted
                    || status == 403 && headers.firstValue("Retry-After").isPresent()) {
                Instant now = clock.instant();
                Instant reset = rateLimitTime(() -> Instant.ofEpochSecond(
                        headers.firstValueAsLong("X-RateLimit-Reset").orElse(now.getEpochSecond())), now);
                Instant retry = rateLimitTime(() -> now.plusSeconds(Math.max(0,
                        headers.firstValueAsLong("Retry-After").orElse(60))), now.plusSeconds(60));
                admission.coolDown(reset.isAfter(retry) ? reset : retry);
                if (status != 200) {
                    throw new Failure("PROVIDER_COOLDOWN");
                }
            }
            // Throw from the header handler so error response bodies are never read.
            if (status != 200) {
                throw new Failure("GITHUB_HTTP_ERROR", status);
            }
            if (!headers.firstValue("Content-Encoding").orElse("identity").equalsIgnoreCase("identity")) {
                throw new Failure("GITHUB_INVALID_RESPONSE");
            }
            return subscriber;
        });
        try {
            var response = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (budget.workExpired()) {
                throw new Failure("DEADLINE_EXCEEDED");
            }
            return response.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure("GITHUB_UNAVAILABLE");
        } catch (TimeoutException timeoutReached) {
            throw timeoutFailure(budget);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof Failure failure) {
                throw failure;
            }
            if (exception.getCause() instanceof HttpTimeoutException) {
                throw timeoutFailure(budget);
            }
            if (exception.getCause() instanceof BoundedBody.ResponseTooLarge) {
                throw new Failure(countBytes == null ? "LIMIT_REACHED" : "BLOB_SIZE_MISMATCH");
            }
            throw new Failure(budget.workExpired() ? "DEADLINE_EXCEEDED" : "GITHUB_UNAVAILABLE");
        } finally {
            subscriber.stop();
            future.cancel(true);
        }
    }

    private static Instant rateLimitTime(Supplier<Instant> parse, Instant fallback) {
        try {
            return parse.get();
        } catch (NumberFormatException | DateTimeException | ArithmeticException invalid) {
            return fallback;
        }
    }

    private static Failure timeoutFailure(ScanBudget budget) {
        return new Failure(budget.workExpired() ? "DEADLINE_EXCEEDED" : "GITHUB_TIMEOUT");
    }

    record Pin(String commitSha, String treeSha) {}

    static final class Failure extends RuntimeException {
        final String reason;

        private final int httpStatus;

        Failure(String reason) {
            this(reason, 0);
        }

        private Failure(String reason, int httpStatus) {
            super(reason);
            this.reason = reason;
            this.httpStatus = httpStatus;
        }
    }

    enum EntryKind { FILE, DIRECTORY, SYMLINK, GITLINK }

    record TreeEntry(String path, String sha, long size, EntryKind kind) {}
    record Inventory(List<TreeEntry> entries, int inspected, int bytes, List<String> reasons) {}
}

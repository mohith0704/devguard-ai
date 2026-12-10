package dev.devguard.scan;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/scans")
class ScanController {
    private static final int MAX_BODY = 2048;
    private final ScanService scans;
    private final ObjectReader reader;

    ScanController(ScanService scans, ObjectMapper json) {
        this.scans = scans;
        this.reader = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ScanStatus> submit(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) {
            throw tooLarge();
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) {
            throw tooLarge();
        }
        JsonNode body;
        try {
            body = reader.readTree(bytes);
        } catch (IOException invalid) {
            throw invalidRequest();
        }
        if (body == null || !body.isObject() || body.size() != 1 || !body.path("repository").isTextual()) {
            throw invalidRequest();
        }
        ScanStatus scan = scans.submit(RepositorySlug.normalize(body.get("repository").textValue()));
        return ResponseEntity.accepted().location(URI.create("/api/v1/scans/" + scan.id()))
                .cacheControl(CacheControl.noStore()).body(scan);
    }

    @GetMapping("/{id}")
    ResponseEntity<ScanStatus> status(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scans.status(scanId(id)));
    }

    @GetMapping("/{id}/results")
    ResponseEntity<ScanResults> results(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scans.results(scanId(id)));
    }

    private UUID scanId(String id) {
        try {
            UUID uuid = UUID.fromString(id);
            if (!uuid.toString().equalsIgnoreCase(id)) {
                throw new IllegalArgumentException();
            }
            return uuid;
        } catch (IllegalArgumentException malformed) {
            throw new ApiError(404, "SCAN_NOT_FOUND", "Scan does not exist or has expired.");
        }
    }

    @ExceptionHandler(ApiError.class)
    ResponseEntity<ErrorEnvelope> error(ApiError error) {
        var response = ResponseEntity.status(error.status).cacheControl(CacheControl.noStore());
        if (error.retryAfter > 0) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(error.retryAfter));
        }
        return response.body(new ErrorEnvelope(new ErrorBody(error.code, error.getMessage(), UUID.randomUUID())));
    }

    @ExceptionHandler({IOException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorEnvelope> requestError() {
        return error(invalidRequest());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ErrorEnvelope> unavailable() {
        return error(new ApiError(503, "SERVICE_UNAVAILABLE", "Scan storage is temporarily unavailable."));
    }

    private static ApiError invalidRequest() {
        return new ApiError(400, "INVALID_REQUEST", "Provide a JSON object with a repository string.");
    }

    private static ApiError tooLarge() {
        return new ApiError(413, "REQUEST_TOO_LARGE", "Request body exceeds 2 KiB.");
    }

    record ErrorEnvelope(ErrorBody error) {}
    record ErrorBody(String code, String message, UUID requestId) {}
}

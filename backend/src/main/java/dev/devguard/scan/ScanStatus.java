package dev.devguard.scan;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

record ScanStatus(UUID id, String repository, State state, Instant acceptedAt, Instant deadlineAt,
                  Instant finishedAt, String commitSha, String reasonCode, Integer score) {
    enum State {
        @JsonProperty("accepted") ACCEPTED,
        @JsonProperty("running") RUNNING,
        @JsonProperty("completed") COMPLETED,
        @JsonProperty("partial") PARTIAL,
        @JsonProperty("failed") FAILED,
        @JsonProperty("rejected") REJECTED;

        String databaseValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        boolean terminal() {
            return this != ACCEPTED && this != RUNNING;
        }
    }

    static ScanStatus accept(String repository, Instant now) {
        return new ScanStatus(UUID.randomUUID(), repository, State.ACCEPTED, now, now.plusSeconds(60),
                null, null, null, null);
    }
}

package dev.devguard.scan;

import java.time.Duration;
import java.util.function.LongSupplier;

final class ScanBudget {
    static final int MAX_REQUESTS = 60;
    static final int MAX_BLOBS = 50;
    static final int MAX_FILE_BYTES = 256 * 1024;
    static final int MAX_BLOB_BYTES = 2 * 1024 * 1024;
    static final int MAX_OSV_REQUESTS = 5;
    static final int OSV_BATCH_SIZE = 100;
    static final int MAX_PACKAGES = MAX_OSV_REQUESTS * OSV_BATCH_SIZE;
    private int osvRequests;
    private long blobBytes;
    private int blobs;
    private final LongSupplier ticker;
    private final long workDeadline;
    private int requests;

    ScanBudget(Duration remaining, LongSupplier ticker) {
        this.ticker = ticker;
        this.workDeadline = ticker.getAsLong() + remaining.toNanos() - Duration.ofSeconds(5).toNanos();
    }

    boolean workExpired() {
        return workDeadline - ticker.getAsLong() <= 0;
    }

    int requests() {
        return requests;
    }

    int blobs() {
        return blobs;
    }

    long blobBytes() {
        return blobBytes;
    }

    int remainingBlobBytes() {
        return (int) (MAX_BLOB_BYTES - blobBytes);
    }

    void beginBlob() {
        if (workExpired()) {
            throw new GithubClient.Failure("DEADLINE_EXCEEDED");
        }
        if (blobs == MAX_BLOBS) {
            throw new GithubClient.Failure("BLOB_ATTEMPT_LIMIT");
        }
        blobs++;
    }

    void countBlobBytes(int count) {
        blobBytes += count;
    }

    Duration nextRequest() {
        Duration timeout = requestTimeout();
        if (requests == MAX_REQUESTS) {
            throw new GithubClient.Failure("LIMIT_REACHED");
        }
        requests++;
        return timeout;
    }

    int osvRequests() {
        return osvRequests;
    }

    Duration nextOsvRequest() {
        Duration timeout = requestTimeout();
        if (osvRequests >= MAX_OSV_REQUESTS) {
            throw new GithubClient.Failure("OSV_REQUEST_LIMIT");
        }
        osvRequests++;
        return timeout;
    }

    private Duration requestTimeout() {
        long remaining = workDeadline - ticker.getAsLong();
        if (remaining <= 0) {
            throw new GithubClient.Failure("DEADLINE_EXCEEDED");
        }
        return Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(5).toNanos()));
    }
}

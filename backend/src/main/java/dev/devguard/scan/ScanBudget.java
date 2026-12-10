package dev.devguard.scan;

import java.time.Duration;
import java.util.function.LongSupplier;

final class ScanBudget {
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

    Duration nextRequest() {
        long remaining = workDeadline - ticker.getAsLong();
        if (remaining <= 0) {
            throw new GithubClient.Failure("DEADLINE_EXCEEDED");
        }
        if (requests == 60) {
            throw new GithubClient.Failure("LIMIT_REACHED");
        }
        requests++;
        return Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(5).toNanos()));
    }
}

package dev.devguard.scan;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import org.springframework.stereotype.Component;

@Component
class Admission {
    private final Clock clock;
    private final ArrayDeque<Instant> submissions = new ArrayDeque<>();
    private final ArrayDeque<Instant> starts = new ArrayDeque<>();
    private final ArrayDeque<Instant> reads = new ArrayDeque<>();
    private Instant cooldownUntil = Instant.EPOCH;

    Admission(Clock clock) {
        this.clock = clock;
    }

    synchronized void submit() {
        Instant now = clock.instant();
        consume(submissions, now, Duration.ofMinutes(1), 2);
        long cooldown = secondsUntil(now, cooldownUntil);
        if (cooldown > 0) {
            throw new ApiError(429, "PROVIDER_COOLDOWN", "GitHub is temporarily rate limited.", cooldown);
        }
        check(starts, now, Duration.ofHours(1), 20);
    }

    synchronized void accepted() {
        starts.addLast(clock.instant());
    }

    synchronized void read() {
        consume(reads, clock.instant(), Duration.ofMinutes(1), 120);
    }

    synchronized boolean providerCoolingDown() {
        return clock.instant().isBefore(cooldownUntil);
    }

    synchronized void coolDown(Instant until) {
        if (until.isAfter(cooldownUntil)) {
            cooldownUntil = until;
        }
    }

    private void consume(ArrayDeque<Instant> events, Instant now, Duration window, int limit) {
        check(events, now, window, limit);
        events.addLast(now);
    }

    private void check(ArrayDeque<Instant> events, Instant now, Duration window, int limit) {
        while (!events.isEmpty() && !events.getFirst().plus(window).isAfter(now)) {
            events.removeFirst();
        }
        if (events.size() >= limit) {
            throw new ApiError(429, "RATE_LIMITED", "Request rate limit reached.",
                    secondsUntil(now, events.getFirst().plus(window)));
        }
    }

    private long secondsUntil(Instant now, Instant until) {
        Duration difference = Duration.between(now, until);
        return difference.isNegative() ? 0 : difference.getSeconds() + (difference.getNano() == 0 ? 0 : 1);
    }
}

package dev.devguard.scan;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class ScanService {
    private static final Logger LOG = LoggerFactory.getLogger(ScanService.class);
    private static final Duration RETENTION = Duration.ofDays(7);
    private final Semaphore reservations = new Semaphore(2);
    private final ScanStore store;
    private final GithubClient github;
    private final Admission admission;
    private final RepositoryChecks checks;
    private final Executor workers;
    private final Clock clock;

    ScanService(ScanStore store, GithubClient github, Admission admission,
                @Qualifier("scanWorkers") Executor workers, Clock clock, RepositoryChecks checks) {
        this.store = store;
        this.github = github;
        this.admission = admission;
        this.workers = workers;
        this.clock = clock;
        this.checks = checks;
    }

    synchronized ScanStatus submit(String repository) {
        admission.submit();
        if (!reservations.tryAcquire()) {
            throw new ApiError(429, "SCAN_CAPACITY", "All scan workers are busy.", 2);
        }
        ScanStatus scan = ScanStatus.accept(repository, clock.instant());
        try {
            store.insert(scan);
            admission.accepted();
            workers.execute(() -> run(scan));
        } catch (RejectedExecutionException stopped) {
            // The scan was persisted, so keep its ID available and let expiry recover it.
            reservations.release();
            LOG.warn("Scan dispatch unavailable for {}", scan.id());
        } catch (RuntimeException failure) {
            reservations.release();
            throw failure;
        }
        return scan;
    }

    ScanStatus status(UUID id) {
        admission.read();
        Instant now = clock.instant();
        store.expire(id, now);
        return store.find(id, now.minus(RETENTION)).orElseThrow(
                () -> new ApiError(404, "SCAN_NOT_FOUND", "Scan does not exist or has expired."));
    }

    List<ScanStatus> history(String repository, int limit) {
        admission.read();
        return store.history(repository, clock.instant().minus(RETENTION), limit);
    }

    ScanResults results(UUID id) {
        admission.read();
        Instant now = clock.instant();
        store.expire(id, now);
        return store.results(id, now.minus(RETENTION));
    }

    @Scheduled(fixedDelay = 1000)
    void recover() {
        try {
            store.expireBatch(clock.instant());
        } catch (DataAccessException failure) {
            LOG.warn("Scan recovery could not reach persistence");
        }
    }

    @Scheduled(fixedDelay = 60000)
    void prune() {
        try {
            store.prune(clock.instant().minus(RETENTION));
        } catch (DataAccessException failure) {
            LOG.warn("Scan retention cleanup could not reach persistence");
        }
    }

    private void run(ScanStatus scan) {
        try {
            Instant now = clock.instant();
            if (!store.claim(scan.id(), now)) {
                return;
            }
            scanPublicRepository(scan, new ScanBudget(Duration.between(now, scan.deadlineAt()), System::nanoTime));
        } catch (RuntimeException failure) {
            // Keep raw provider and database exception text out of logs.
            LOG.warn("Scan {} could not publish progress; deadline recovery remains active", scan.id());
        } finally {
            reservations.release();
        }
    }

    private void scanPublicRepository(ScanStatus scan, ScanBudget budget) {
        boolean publicVerified = false;
        GithubClient.Pin pin;
        try {
            String branch = github.verifyPublic(scan.repository(), budget);
            publicVerified = true;
            pin = github.pin(scan.repository(), branch, budget);
        } catch (GithubClient.Failure failure) {
            ScanStatus.State state = failure.reason.equals("REPOSITORY_UNAVAILABLE")
                    ? ScanStatus.State.REJECTED : ScanStatus.State.FAILED;
            publish(scan, state, failure.reason, publicVerified, null);
            return;
        }
        ScanResults.Report report = checks.inspect(scan.repository(), pin, budget);
        store.finishReport(scan.id(), clock.instant(), pin, report);
        pruneRepository(scan);
    }

    private void publish(ScanStatus scan, ScanStatus.State state, String reason,
                         boolean publicVerified, GithubClient.Pin pin) {
        store.finish(scan.id(), clock.instant(), state, reason, publicVerified, pin);
        pruneRepository(scan);
    }

    private void pruneRepository(ScanStatus scan) {
        try {
            store.pruneRepository(scan.repository());
        } catch (DataAccessException failure) {
            LOG.warn("Per-repository scan retention cleanup failed for {}", scan.id());
        }
    }
}

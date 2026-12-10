package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ScanCapacityTest {
    @Test
    void boundsConcurrentWorkersAndReleasesCapacityAfterAnUnexpectedFailure() throws InterruptedException {
        var store = mock(ScanStore.class);
        var github = mock(GithubClient.class);
        var admissionClock = mock(Clock.class);
        var now = new AtomicReference<>(Instant.parse("2026-12-10T12:00:00Z"));
        when(admissionClock.instant()).thenAnswer(call -> now.get());
        var admission = new Admission(admissionClock);
        var workers = new DevGuardApplication().scanWorkers();
        var started = new CountDownLatch(2);
        var resume = new CountDownLatch(1);
        var scans = new ScanService(store, github, admission, workers, Clock.systemUTC(),
                new RepositoryChecks(github, mock(OsvClient.class)));
        when(store.claim(any(), any())).thenReturn(true);
        when(github.verifyPublic(any(), any())).thenAnswer(call -> {
            started.countDown();
            if (!resume.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Test did not release workers");
            }
            throw new IllegalStateException("synthetic worker failure");
        });

        try {
            scans.submit("example/one");
            scans.submit("example/two");
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(workers.getActiveCount()).isEqualTo(2);
            now.updateAndGet(value -> value.plusSeconds(61));
            assertThatThrownBy(() -> scans.submit("example/three"))
                    .isInstanceOfSatisfying(ApiError.class, error -> {
                        assertThat(error.status).isEqualTo(429);
                        assertThat(error.code).isEqualTo("SCAN_CAPACITY");
                        assertThat(error.retryAfter).isPositive();
                    });
            assertThat(workers.getQueue()).isEmpty();
            verify(store, times(2)).insert(any());

            resume.countDown();
            await().atMost(Duration.ofSeconds(2)).until(() -> workers.getCompletedTaskCount() == 2);
            assertThat(scans.submit("example/four").state()).isEqualTo(ScanStatus.State.ACCEPTED);
            verify(store, times(3)).insert(any());
        } finally {
            resume.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}

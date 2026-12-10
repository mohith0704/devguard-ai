package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ScanBudgetTest {
    @Test
    void capsEachRequestAndPreservesPublicationWindow() {
        AtomicLong ticker = new AtomicLong();
        ScanBudget budget = new ScanBudget(Duration.ofSeconds(60), ticker::get);
        assertThat(budget.nextRequest()).isEqualTo(Duration.ofSeconds(5));
        ticker.set(Duration.ofSeconds(54).toNanos());
        assertThat(budget.nextRequest()).isEqualTo(Duration.ofSeconds(1));
        ticker.set(Duration.ofSeconds(55).toNanos());
        assertThatThrownBy(budget::nextRequest).isInstanceOf(GithubClient.Failure.class)
                .hasMessage("DEADLINE_EXCEEDED");
    }

    @Test
    void stopsBeforeIssuingRequestSixtyOne() {
        ScanBudget budget = new ScanBudget(Duration.ofSeconds(60), () -> 0);
        for (int attempt = 0; attempt < 60; attempt++) {
            budget.nextRequest();
        }
        assertThatThrownBy(budget::nextRequest).isInstanceOf(GithubClient.Failure.class)
                .hasMessage("LIMIT_REACHED");
    }
}

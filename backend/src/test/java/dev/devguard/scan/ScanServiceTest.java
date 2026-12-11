package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScanServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private final ScanStore store = mock(ScanStore.class);
    private final GithubClient github = mock(GithubClient.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ArrayDeque<Runnable> work = new ArrayDeque<>();
    private final ScanService service = new ScanService(store, github, new Admission(clock), work::addLast, clock,
            new RepositoryChecks(github, mock(OsvClient.class)));

    @Test
    void acceptancePrecedesClaimAndVerifiedEmptyTreeCompletes() {
        when(store.claim(any(), eq(NOW))).thenReturn(true);
        when(github.verifyPublic(eq("owner/repo"), any())).thenReturn("main");
        var pin = new GithubClient.Pin("a".repeat(40), "b".repeat(40));
        when(github.pin(eq("owner/repo"), eq("main"), any())).thenReturn(pin);

        when(github.tree(eq("owner/repo"), eq(pin.treeSha()), any()))
                .thenReturn(new GithubClient.Inventory(List.of(), 0, 60, List.of()));
        var accepted = service.submit("owner/repo");
        assertThat(accepted.state()).isEqualTo(ScanStatus.State.ACCEPTED);
        assertThat(accepted.deadlineAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(accepted.score()).isNull();
        work.removeFirst().run();

        var order = inOrder(store, github);
        order.verify(store).insert(accepted);
        order.verify(store).claim(accepted.id(), NOW);
        order.verify(github).verifyPublic(eq("owner/repo"), any());
        order.verify(github).pin(eq("owner/repo"), eq("main"), any());
        order.verify(github).tree(eq("owner/repo"), eq(pin.treeSha()), any());
        var report = org.mockito.ArgumentCaptor.forClass(ScanResults.Report.class);
        order.verify(store).finishReport(eq(accepted.id()), eq(NOW), eq(pin), report.capture());
        assertThat(report.getValue().state()).isEqualTo(ScanStatus.State.COMPLETED);
        assertThat(report.getValue().reason()).isNull();
    }

    @Test
    void privateRepositoryIsRejectedBeforePinResolution() {
        when(store.claim(any(), eq(NOW))).thenReturn(true);
        when(github.verifyPublic(eq("owner/private"), any()))
                .thenThrow(new GithubClient.Failure("REPOSITORY_UNAVAILABLE"));
        var accepted = service.submit("owner/private");
        work.removeFirst().run();
        verify(github, never()).pin(any(), any(), any());
        verify(store).finish(accepted.id(), NOW, ScanStatus.State.REJECTED, "REPOSITORY_UNAVAILABLE", false, null, 0);
    }

    @Test
    void pinFailurePreservesPublicVerificationAndRequestCount() {
        when(store.claim(any(), eq(NOW))).thenReturn(true);
        when(github.verifyPublic(eq("owner/repo"), any())).thenAnswer(invocation -> {
            invocation.<ScanBudget>getArgument(1).nextRequest();
            return "main";
        });
        when(github.pin(eq("owner/repo"), eq("main"), any())).thenAnswer(invocation -> {
            invocation.<ScanBudget>getArgument(2).nextRequest();
            throw new GithubClient.Failure("GITHUB_HTTP_ERROR");
        });
        var accepted = service.submit("owner/repo");
        work.removeFirst().run();

        verify(github, never()).tree(any(), any(), any());
        verify(store).finish(accepted.id(), NOW, ScanStatus.State.FAILED, "GITHUB_HTTP_ERROR", true, null, 2);
    }

    @Test
    void abandonedWorkIsRecoveredAndUnclaimableRowsDoNotCallGitHub() {
        service.submit("owner/repo");
        work.removeFirst().run();
        service.recover();
        verify(github, never()).verifyPublic(any(), any());
        verify(store).expireBatch(NOW);
    }

    @Test
    void rateLimitsSubmissionsBeforePersistingMoreWork() {
        service.submit("owner/first");
        service.submit("owner/second");
        assertThatThrownBy(() -> service.submit("owner/third"))
                .isInstanceOfSatisfying(ApiError.class, error -> assertThat(error.status).isEqualTo(429));
        assertThat(work).hasSize(2);
    }
}

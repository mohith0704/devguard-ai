package dev.devguard.scan;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** Runs the real application with test-only upstream addresses and an advanceable admission clock. */
public final class E2eBackend {
    private static final String UPSTREAM = "http://127.0.0.1:18091";

    private E2eBackend() {}

    public static void main(String[] args) {
        new SpringApplicationBuilder(DevGuardApplication.class, Fixtures.class)
                .run("--server.address=127.0.0.1", "--server.port=8090",
                        "--devguard.frontend-origin=http://localhost:3000", "--devguard.github-token=");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        private final AtomicLong admissionOffset = new AtomicLong();

        @Bean
        @Primary
        Admission fixtureAdmission(Clock clock) {
            return new Admission(new AdmissionClock(clock, admissionOffset));
        }

        @Bean
        @Primary
        GithubClient fixtureGithub(ObjectMapper json, Admission admission, Clock clock) {
            return new GithubClient(URI.create(UPSTREAM), "", json, admission, clock);
        }

        @Bean
        @Primary
        OsvClient fixtureOsv(ObjectMapper json) {
            return new OsvClient(URI.create(UPSTREAM + "/v1/querybatch"), json);
        }

        @Bean
        RouterFunction<ServerResponse> advanceAdmissionWindow() {
            return RouterFunctions.route().POST("/__e2e/advance-admission", request -> {
                admissionOffset.addAndGet(61);
                return ServerResponse.noContent().build();
            }).build();
        }
    }

    private static final class AdmissionClock extends Clock {
        private final Clock clock;
        private final AtomicLong offset;

        AdmissionClock(Clock clock, AtomicLong offset) {
            this.clock = clock;
            this.offset = offset;
        }

        @Override
        public Instant instant() {
            return clock.instant().plusSeconds(offset.get());
        }

        @Override
        public ZoneId getZone() {
            return clock.getZone();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new AdmissionClock(clock.withZone(zone), offset);
        }
    }
}

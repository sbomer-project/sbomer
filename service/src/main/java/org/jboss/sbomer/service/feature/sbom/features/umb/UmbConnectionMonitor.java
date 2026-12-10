/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2023 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jboss.sbomer.service.feature.sbom.features.umb;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import org.jboss.sbomer.service.feature.sbom.config.features.UmbConfig;

import io.quarkus.arc.Unremovable;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.health.HealthReport;
import io.smallrye.reactive.messaging.health.HealthReporter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Monitors the health of the UMB AMQP channels and logs <b>transitions only</b>: a single line when the connection is
 * lost and a single line when it is re-established (SBOMER-604, NFR-007/NFR-008). Polling the SmallRye Reactive
 * Messaging health state on a schedule gives rate-limiting for free, no matter how often the connection flaps.
 *
 * <p>
 * The {@link HealthReporter} beans are queried directly instead of the {@code HealthCenter}, because the Quarkus
 * {@code quarkus.messaging.health.*} filter (which removes the UMB channels from the health endpoints, so that a dead
 * broker cannot fail probes) also filters the HealthCenter's aggregated reports.
 *
 * <p>
 * The messages include an explicit ISO-8601 instant, because the console log format contains no date.
 *
 * <p>
 * The current state ({@link #getState()}, {@link #getSince()}) is exposed for stats and further use.
 *
 * @deprecated UMB is being decommissioned (SBOMER-503). This code is disabled rather than removed and is active only
 *             when {@code sbomer.features.umb.enabled} and the {@code umb} runtime toggle are on.
 */
@Deprecated(forRemoval = false)
@ApplicationScoped
@Unremovable
@Slf4j
public class UmbConnectionMonitor {

    /**
     * The UMB channels whose health is monitored.
     */
    private static final List<String> UMB_CHANNELS = List.of("errata", "builds", "finished");

    public enum State {
        /** At least one UMB channel is not ready. */
        DISCONNECTED,
        /** All UMB channels are ready. */
        CONNECTED,
        /** UMB is statically disabled; nothing is monitored. */
        DISABLED
    }

    @Inject
    UmbConfig umbConfig;

    // @Any: the connectors are qualified with their connector literal, a default lookup would find none of them
    @Inject
    @Any
    Instance<HealthReporter> reporters;

    /**
     * The current connection state.
     */
    @Getter
    private volatile State state = State.DISABLED;

    /**
     * When the current state was entered.
     */
    @Getter
    private volatile Instant since = Instant.now();

    @Scheduled(
            every = "${sbomer.features.umb.monitor-interval:15s}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void check() {
        if (!umbConfig.isEnabled()) {
            transition(State.DISABLED, null);
            return;
        }

        List<HealthReport.ChannelInfo> umbChannels = reporters.stream()
                .flatMap(reporter -> reporter.getReadiness().getChannels().stream())
                .filter(channel -> UMB_CHANNELS.contains(channel.getChannel()))
                .toList();

        if (umbChannels.isEmpty()) {
            return;
        }

        List<HealthReport.ChannelInfo> failing = umbChannels.stream().filter(channel -> !channel.isOk()).toList();

        if (failing.isEmpty()) {
            transition(State.CONNECTED, null);
        } else {
            transition(
                    State.DISCONNECTED,
                    failing.stream()
                            .map(channel -> String.format("%s: %s", channel.getChannel(), channel.getMessage()))
                            .collect(Collectors.joining("; ")));
        }
    }

    private void transition(State newState, String cause) {
        State previous = state;

        if (previous == newState) {
            return;
        }

        state = newState;
        since = Instant.now();

        switch (newState) {
            case CONNECTED -> log.info("UMB connected at {}", since);
            case DISCONNECTED -> log.warn("UMB disconnected at {}: {}", since, cause == null ? "unknown" : cause);
            case DISABLED -> log.info("UMB connection monitoring is disabled at {}", since);
        }
    }

    /**
     * Whether all UMB channels are currently ready.
     *
     * @return {@code true} when connected
     */
    public boolean isConnected() {
        return state == State.CONNECTED;
    }
}

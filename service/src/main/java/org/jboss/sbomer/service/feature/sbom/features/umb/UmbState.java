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

import java.util.List;
import java.util.Map;

import org.jboss.sbomer.service.feature.FeatureFlags;
import org.jboss.sbomer.service.feature.sbom.config.features.UmbConfig;

import io.quarkus.arc.Unremovable;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.vertx.ConsumeEvent;
import io.smallrye.reactive.messaging.ChannelRegistry;
import io.smallrye.reactive.messaging.PausableChannel;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

/**
 * The single source of truth for the effective state of the UMB integration (SBOMER-604, FR-1.1/FR-1.3).
 *
 * <p>
 * The effective state combines two switches:
 *
 * <ul>
 * <li>the <b>static</b> configuration switch {@code sbomer.features.umb.enabled} (environment variable
 * {@code SBOMER_FEATURES_UMB_ENABLED}) — a hard guarantee: when off, no AMQP channel is enabled and SBOMer never
 * connects to UMB, never reads the keystore and never sends; changing it requires a redeploy;
 * <li>the <b>runtime</b> Unleash toggle {@code umb} (config default {@code SBOMER_FEATURE_UMB_ENABLED}, default
 * {@code true}) — toggling it at runtime pauses/resumes consumption from the UMB channels. Producing is gated on the
 * same state.
 * </ul>
 *
 * <p>
 * All UMB code paths (consumer, producer, stats, the {@code /notify} endpoint) must consult {@link #isActive()} instead
 * of checking {@link UmbConfig} or {@link org.jboss.sbomer.service.feature.FeatureFlags} directly.
 */
@ApplicationScoped
@Unremovable
@Slf4j
public class UmbState {

    /**
     * The inbound UMB channels that are paused/resumed when the runtime toggle changes.
     */
    private static final List<String> INCOMING_CHANNELS = List.of("errata", "builds");

    @Inject
    UmbConfig umbConfig;

    @Inject
    FeatureFlags featureFlags;

    @Inject
    ChannelRegistry channelRegistry;

    /**
     * Whether the UMB integration is enabled by the <b>static</b> configuration switch
     * ({@code sbomer.features.umb.enabled}).
     *
     * @return {@code true} if UMB is statically enabled, {@code false} otherwise
     */
    public boolean isStaticallyEnabled() {
        return umbConfig.isEnabled();
    }

    /**
     * The <b>effective</b> state of the UMB integration: statically enabled <b>and</b> the runtime toggle is on. When
     * {@code false}, no UMB message is consumed or produced.
     *
     * @return {@code true} if UMB is active, {@code false} otherwise
     */
    public boolean isActive() {
        return umbConfig.isEnabled() && featureFlags.umbEnabled();
    }

    void onStart(@Observes StartupEvent ev) {
        log.info(
                "UMB integration: static={}, runtime-toggle={}, active={}",
                isStaticallyEnabled(),
                featureFlags.umbEnabled(),
                isActive());

        if (isStaticallyEnabled()) {
            // Align the channels with the initial toggle state: if the runtime toggle is
            // off at startup, do not consume anything until it is switched on.
            setChannelsPaused(!featureFlags.umbEnabled());
        }
    }

    /**
     * Listens for feature flag changes and pauses or resumes the UMB channels when the {@code umb} runtime toggle
     * changes. Pausing stops message delivery (the AMQP receiver stops getting credit), while the connection itself may
     * stay open — fully disconnecting requires {@code sbomer.features.umb.enabled=false} and a redeploy.
     *
     * @param flags the changed toggles
     */
    @ConsumeEvent(FeatureFlags.EVENT_NAME)
    void onFeatureFlagChange(Map<String, Boolean> flags) {
        Boolean umb = flags.get(FeatureFlags.TOGGLE_UMB);

        if (umb == null) {
            return;
        }

        log.info("UMB integration runtime toggle changed: active={}", isActive());

        if (isStaticallyEnabled()) {
            setChannelsPaused(!umb);
        }
    }

    private void setChannelsPaused(boolean paused) {
        for (String channel : INCOMING_CHANNELS) {
            PausableChannel pausable = channelRegistry.getPausable(channel);

            if (pausable == null) {
                log.debug(
                        "Channel '{}' is not pausable, cannot {} it; UMB messages will be filtered in the consumer instead",
                        channel,
                        paused ? "pause" : "resume");
                continue;
            }

            if (paused && !pausable.isPaused()) {
                log.info("Pausing UMB channel '{}'", channel);
                pausable.pause();
            } else if (!paused && pausable.isPaused()) {
                log.info("Resuming UMB channel '{}'", channel);
                pausable.resume();
            }
        }
    }
}

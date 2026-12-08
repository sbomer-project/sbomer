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
package org.jboss.sbomer.service.test.integ.feature.sbom.messaging;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.jboss.sbomer.service.feature.FeatureFlags;
import org.jboss.sbomer.service.feature.sbom.features.umb.consumer.PncNotificationHandler;
import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.smallrye.reactive.messaging.ChannelRegistry;
import io.smallrye.reactive.messaging.PausableChannel;
import io.vertx.mutiny.core.eventbus.EventBus;
import jakarta.inject.Inject;

/**
 * Verifies that the {@code umb} runtime toggle pauses and resumes the incoming UMB channels: the toggle change is
 * published on the Vert.x event bus (as {@link FeatureFlags} does on Unleash updates) and {@code UmbState} pauses or
 * resumes the {@code errata} and {@code builds} channels. Covers the pausable-channel mechanism behind AC-004 (decision
 * D-017).
 */
@QuarkusTest
@TestProfile(TestUmbProfile.class)
class UmbChannelPauseIT {

    @Inject
    ChannelRegistry channelRegistry;

    @Inject
    EventBus bus;

    @InjectSpy
    PncNotificationHandler handler;

    @Test
    void testToggleOffPausesAndToggleOnResumesChannels() {
        PausableChannel errata = channelRegistry.getPausable("errata");
        PausableChannel builds = channelRegistry.getPausable("builds");

        assertTrue(errata != null && builds != null, "Both UMB channels must be pausable");
        assertFalse(errata.isPaused());
        assertFalse(builds.isPaused());

        bus.publish(FeatureFlags.EVENT_NAME, Map.of(FeatureFlags.TOGGLE_UMB, false));

        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(errata::isPaused);
        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(builds::isPaused);

        bus.publish(FeatureFlags.EVENT_NAME, Map.of(FeatureFlags.TOGGLE_UMB, true));

        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> !errata.isPaused());
        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> !builds.isPaused());
    }

    // NOTE on delivery-level coverage: publishing the toggle-change event only pauses the channels;
    // UmbState#isActive() re-reads the Unleash state on every message, which cannot be flipped in tests
    // (the Unleash extension is inactive and always returns the config default). The delivery-level
    // guarantee -- nothing is processed while the runtime toggle is off -- is therefore covered by
    // UmbRuntimeToggleOffIT, which starts with SBOMER_FEATURE_UMB_ENABLED=false. Pausing alone does not
    // stop messages already requested by the subscriber (D-017); the consumer gate catches those.
}

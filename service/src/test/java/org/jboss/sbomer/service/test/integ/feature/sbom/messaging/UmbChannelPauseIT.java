package org.jboss.sbomer.service.test.integ.feature.sbom.messaging;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.jboss.sbomer.service.feature.FeatureFlags;
import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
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
}

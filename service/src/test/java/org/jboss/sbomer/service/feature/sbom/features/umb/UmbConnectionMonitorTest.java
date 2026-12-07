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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.jboss.sbomer.service.feature.sbom.config.features.UmbConfig;
import org.jboss.sbomer.service.feature.sbom.features.umb.UmbConnectionMonitor.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.smallrye.reactive.messaging.health.HealthReport;
import io.smallrye.reactive.messaging.health.HealthReport.ChannelInfo;
import io.smallrye.reactive.messaging.providers.extension.HealthCenter;

class UmbConnectionMonitorTest {

    UmbConfig umbConfig;
    HealthCenter healthCenter;

    UmbConnectionMonitor monitor;

    @BeforeEach
    void setUp() {
        umbConfig = mock(UmbConfig.class);
        healthCenter = mock(HealthCenter.class);

        monitor = new UmbConnectionMonitor();
        monitor.umbConfig = umbConfig;
        monitor.healthCenter = healthCenter;

        when(umbConfig.isEnabled()).thenReturn(true);
        when(healthCenter.isInitialized()).thenReturn(true);
    }

    private void readiness(ChannelInfo... channels) {
        when(healthCenter.getReadiness()).thenReturn(new HealthReport(List.of(channels)));
    }

    @Test
    void testDisabledStaysDisabled() {
        when(umbConfig.isEnabled()).thenReturn(false);

        monitor.check();

        assertEquals(State.DISABLED, monitor.getState());
        assertFalse(monitor.isConnected());
    }

    @Test
    void testAllChannelsOkMeansConnected() {
        readiness(new ChannelInfo("errata", true), new ChannelInfo("builds", true), new ChannelInfo("finished", true));

        monitor.check();

        assertEquals(State.CONNECTED, monitor.getState());
        assertTrue(monitor.isConnected());
    }

    @Test
    void testFailingChannelMeansDisconnected() {
        readiness(
                new ChannelInfo("errata", true),
                new ChannelInfo("builds", false, "Connection refused"),
                new ChannelInfo("finished", true));

        monitor.check();

        assertEquals(State.DISCONNECTED, monitor.getState());
        assertFalse(monitor.isConnected());
    }

    @Test
    void testOnlyTransitionsAreLogged() {
        // First check: disconnected
        readiness(new ChannelInfo("errata", false, "Connection refused"));
        monitor.check();
        assertEquals(State.DISCONNECTED, monitor.getState());

        // Same state again: no change
        readiness(new ChannelInfo("errata", false, "Connection refused"));
        monitor.check();
        assertEquals(State.DISCONNECTED, monitor.getState());

        // Recovery
        readiness(new ChannelInfo("errata", true));
        monitor.check();
        assertEquals(State.CONNECTED, monitor.getState());

        // Loss again
        readiness(new ChannelInfo("errata", false, "Connection refused"));
        monitor.check();
        assertEquals(State.DISCONNECTED, monitor.getState());
    }

    @Test
    void testUnrelatedChannelsAreIgnored() {
        readiness(new ChannelInfo("some-other-channel", false, "whatever"));

        // No UMB channels in the report: state is unchanged
        monitor.check();
        assertEquals(State.DISABLED, monitor.getState());
    }

    @Test
    void testNotInitializedIsIgnored() {
        when(healthCenter.isInitialized()).thenReturn(false);

        monitor.check();

        assertEquals(State.DISABLED, monitor.getState());
    }
}

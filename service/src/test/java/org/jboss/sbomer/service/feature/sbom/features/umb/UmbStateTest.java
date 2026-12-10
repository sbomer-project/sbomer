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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.jboss.sbomer.service.feature.FeatureFlags;
import org.jboss.sbomer.service.feature.sbom.config.features.UmbConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.smallrye.reactive.messaging.ChannelRegistry;
import io.smallrye.reactive.messaging.PausableChannel;

class UmbStateTest {

    UmbConfig umbConfig;
    FeatureFlags featureFlags;
    ChannelRegistry channelRegistry;
    UmbState umbState;

    PausableChannel errata;
    PausableChannel builds;

    @BeforeEach
    void setUp() {
        umbConfig = mock(UmbConfig.class);
        featureFlags = mock(FeatureFlags.class);
        channelRegistry = mock(ChannelRegistry.class);
        errata = mock(PausableChannel.class);
        builds = mock(PausableChannel.class);

        umbState = new UmbState();
        umbState.umbConfig = umbConfig;
        umbState.featureFlags = featureFlags;
        umbState.channelRegistry = channelRegistry;

        when(channelRegistry.getPausable("errata")).thenReturn(errata);
        when(channelRegistry.getPausable("builds")).thenReturn(builds);
        when(errata.isPaused()).thenReturn(false);
        when(builds.isPaused()).thenReturn(false);
    }

    @Test
    void testStaticallyEnabledFollowsConfig() {
        when(umbConfig.isEnabled()).thenReturn(true);
        assertTrue(umbState.isStaticallyEnabled());

        when(umbConfig.isEnabled()).thenReturn(false);
        assertFalse(umbState.isStaticallyEnabled());
    }

    @Test
    void testActiveOnlyWhenBothSwitchesAreOn() {
        // Static off wins over everything
        when(umbConfig.isEnabled()).thenReturn(false);
        when(featureFlags.umbEnabled()).thenReturn(true);
        assertFalse(umbState.isActive());

        // Runtime toggle off
        when(umbConfig.isEnabled()).thenReturn(true);
        when(featureFlags.umbEnabled()).thenReturn(false);
        assertFalse(umbState.isActive());

        // Both on
        when(featureFlags.umbEnabled()).thenReturn(true);
        assertTrue(umbState.isActive());
    }

    @Test
    void testToggleOffPausesChannels() {
        when(umbConfig.isEnabled()).thenReturn(true);
        when(featureFlags.umbEnabled()).thenReturn(false);

        umbState.onFeatureFlagChange(Map.of(FeatureFlags.TOGGLE_UMB, false));

        verify(errata).pause();
        verify(builds).pause();
    }

    @Test
    void testToggleOnResumesChannels() {
        when(umbConfig.isEnabled()).thenReturn(true);
        when(featureFlags.umbEnabled()).thenReturn(true);
        when(errata.isPaused()).thenReturn(true);
        when(builds.isPaused()).thenReturn(true);

        umbState.onFeatureFlagChange(Map.of(FeatureFlags.TOGGLE_UMB, true));

        verify(errata).resume();
        verify(builds).resume();
    }

    @Test
    void testToggleChangeIsIgnoredWhenStaticallyDisabled() {
        when(umbConfig.isEnabled()).thenReturn(false);
        when(featureFlags.umbEnabled()).thenReturn(true);

        umbState.onFeatureFlagChange(Map.of(FeatureFlags.TOGGLE_UMB, false));

        verifyNoInteractions(errata, builds);
    }

    @Test
    void testUnrelatedToggleChangesAreIgnored() {
        when(umbConfig.isEnabled()).thenReturn(true);

        umbState.onFeatureFlagChange(Map.of(FeatureFlags.TOGGLE_S3_STORAGE, false));

        verifyNoInteractions(errata, builds);
    }
}

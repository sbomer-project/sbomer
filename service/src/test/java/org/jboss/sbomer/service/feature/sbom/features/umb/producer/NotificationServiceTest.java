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
package org.jboss.sbomer.service.feature.sbom.features.umb.producer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.jboss.sbomer.service.feature.FeatureFlags;
import org.jboss.sbomer.service.feature.errors.FeatureDisabledException;
import org.jboss.sbomer.service.feature.sbom.config.SbomerConfig;
import org.jboss.sbomer.service.feature.sbom.features.umb.UmbState;
import org.jboss.sbomer.service.feature.sbom.model.Sbom;
import org.jboss.sbomer.service.feature.sbom.service.SbomRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationServiceTest {

    SbomerConfig sbomerConfig;
    SbomRepository sbomRepository;
    FeatureFlags featureFlags;
    UmbState umbState;
    AmqpMessageProducer amqpMessageProducer;
    GenerationFinishedMessageBodyValidator validator;

    NotificationService notificationService;

    @BeforeEach
    void setUp() {
        sbomerConfig = mock(SbomerConfig.class);
        sbomRepository = mock(SbomRepository.class);
        featureFlags = mock(FeatureFlags.class);
        umbState = mock(UmbState.class);
        amqpMessageProducer = mock(AmqpMessageProducer.class);
        validator = mock(GenerationFinishedMessageBodyValidator.class);

        notificationService = new NotificationService();
        notificationService.sbomerConfig = sbomerConfig;
        notificationService.sbomRepository = sbomRepository;
        notificationService.featureFlags = featureFlags;
        notificationService.umbState = umbState;
        notificationService.amqpMessageProducer = amqpMessageProducer;
        notificationService.validator = validator;
    }

    @Test
    void testThrowsWhenUmbIsInactive() {
        when(featureFlags.isDryRun()).thenReturn(false);
        when(umbState.isActive()).thenReturn(false);

        assertThrows(
                FeatureDisabledException.class,
                () -> notificationService.notifyCompleted(List.of(mock(Sbom.class))));

        // The producer must never be touched when UMB is inactive
        verifyNoInteractions(amqpMessageProducer);
    }

    @Test
    void testThrowsWhenDryRun() {
        when(featureFlags.isDryRun()).thenReturn(true);
        when(umbState.isActive()).thenReturn(true);

        assertThrows(
                FeatureDisabledException.class,
                () -> notificationService.notifyCompleted(List.of(mock(Sbom.class))));

        verifyNoInteractions(amqpMessageProducer);
    }
}

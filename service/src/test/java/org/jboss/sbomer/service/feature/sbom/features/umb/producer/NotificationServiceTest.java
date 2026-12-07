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

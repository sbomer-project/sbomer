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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Build;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.GenerationFinishedMessageBody;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Sbom;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Sbom.PncBuildGenerationRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.enterprise.inject.Instance;

class AmqpMessageProducerTest {

    @SuppressWarnings("unchecked")
    private final Instance<Emitter<String>> emitterInstance = mock(Instance.class);

    @SuppressWarnings("unchecked")
    private final Emitter<String> emitter = mock(Emitter.class);

    private AmqpMessageProducer producer;

    @BeforeEach
    void setUp() {
        when(emitterInstance.isUnsatisfied()).thenReturn(false);
        when(emitterInstance.get()).thenReturn(emitter);

        producer = new AmqpMessageProducer();
        producer.emitter = emitterInstance;
    }

    private static GenerationFinishedMessageBody message() {
        PncBuildGenerationRequest request = PncBuildGenerationRequest.builder()
                .id("AABB")
                .type(GenerationRequestType.BUILD)
                .build(Build.builder().id("BIDBID").build())
                .build();

        return GenerationFinishedMessageBody.builder()
                .purl("pkg:maven/org.acme/test@1.0.0")
                .sbom(Sbom.builder().id("SBOM1").generationRequest(request).build())
                .build();
    }

    @Test
    void testEmitterFailureIsCountedAsDropped() {
        // E.g. the emitter buffer is full because the broker is unreachable
        doThrow(new IllegalStateException("The emitter buffer is full")).when(emitter).send(any(Message.class));

        assertDoesNotThrow(() -> producer.notify(message()));
        assertEquals(1, producer.getDroppedMessages());
        assertEquals(0, producer.getAckedMessages());
        assertEquals(0, producer.getNackedMessages());
    }

    @Test
    void testSuccessfulSendIsNotDropped() {
        assertDoesNotThrow(() -> producer.notify(message()));
        assertEquals(0, producer.getDroppedMessages());
    }

    @Test
    void testAckUpdatesLastMessageTime() throws Exception {
        producer.notify(message());

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<org.eclipse.microprofile.reactive.messaging.Message<String>> captor = org.mockito.ArgumentCaptor
                .forClass(org.eclipse.microprofile.reactive.messaging.Message.class);
        org.mockito.Mockito.verify(emitter).send(captor.capture());
        org.eclipse.microprofile.reactive.messaging.Message<String> sent = captor.getValue();

        // Nothing acknowledged yet
        assertEquals(null, producer.getLastMessageTime());

        // The broker acknowledges the send
        sent.ack().toCompletableFuture().get();

        assertNotNull(producer.getLastMessageTime());
    }
}

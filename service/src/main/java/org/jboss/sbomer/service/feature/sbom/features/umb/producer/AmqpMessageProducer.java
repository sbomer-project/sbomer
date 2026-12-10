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

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.sbomer.core.features.sbom.utils.ObjectMapperProvider;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.GenerationFinishedMessageBody;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Sbom.ContainerImageGenerationRequest;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Sbom.OperationGenerationRequest;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.model.Sbom.PncBuildGenerationRequest;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.quarkus.arc.Unremovable;
import io.smallrye.reactive.messaging.amqp.OutgoingAmqpMetadata;
import io.smallrye.reactive.messaging.amqp.OutgoingAmqpMetadata.OutgoingAmqpMetadataBuilder;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

/**
 * A message producer sending messages to the AMQP channels.
 *
 * @author Marek Goldmann
 * @deprecated UMB is being decommissioned (SBOMER-503). This code is disabled rather than removed and is active only
 *             when {@code sbomer.features.umb.enabled} and the {@code umb} runtime toggle are on.
 */
@Deprecated(forRemoval = false)
@ApplicationScoped
@Unremovable
@Slf4j
public class AmqpMessageProducer {

    @Inject
    @Channel("finished")
    Instance<Emitter<String>> emitter;

    /**
     * Total number of produced messages that were NACKed by the broker.
     */
    private final AtomicInteger nackedMessages = new AtomicInteger(0);

    /**
     * Total number of messages that were dropped locally, e.g. because the emitter buffer was full (the broker is
     * unreachable or slow). Dropped messages are counted and logged, never propagated to the caller (SBOMER-604,
     * NFR-009).
     */
    private final AtomicInteger droppedMessages = new AtomicInteger(0);

    /**
     * When the last message was acknowledged by the broker. In-memory: resets on restart.
     */
    private final AtomicReference<Instant> lastMessageTime = new AtomicReference<>(null);

    /**
     * Total number of produced messages that were ACKed by the broker.
     */
    private final AtomicInteger ackedMessages = new AtomicInteger(0);

    /**
     * Publish the provided {@link GenerationFinishedMessageBody} {@code msg} to the channel by using an {@link Emitter}
     * and wait for the acknowledgement.
     *
     * @param msg the {@link GenerationFinishedMessageBody} message body to send
     */
    public void notify(GenerationFinishedMessageBody msg) {
        if (emitter.isUnsatisfied()) {
            log.error("About to send a generation finished notification, but could not obtain the emitter");
            return;
        }

        if (msg == null) {
            log.warn("A message body was expected, but got null, not sending anything");
            return;
        }

        String data;

        try {
            data = ObjectMapperProvider.json().writeValueAsString(msg);
            log.debug(data);
        } catch (JsonProcessingException e) {
            // TODO: This is a fatal failure, other systems may depend on it, handle it better!
            log.error("Unable to convert message content into JSON, this is unexpected", e);
            return;
        }

        OutgoingAmqpMetadataBuilder metadataBuilder = OutgoingAmqpMetadata.builder();

        // Add main generation request identifier
        metadataBuilder.withApplicationProperty("generation_request_id", msg.getSbom().getGenerationRequest().getId());

        // Add headers specific to the generation request type
        switch (msg.getSbom().getGenerationRequest().getType()) {
            case BUILD:
                metadataBuilder.withApplicationProperty(
                        "pnc_build_id",
                        ((PncBuildGenerationRequest) msg.getSbom().getGenerationRequest()).getBuild().getId());
                break;
            case CONTAINERIMAGE:
                metadataBuilder.withApplicationProperty(
                        "container_image",
                        ((ContainerImageGenerationRequest) msg.getSbom().getGenerationRequest()).getContainerImage()
                                .getName());
                break;
            case OPERATION:
                metadataBuilder.withApplicationProperty(
                        "operation_id",
                        ((OperationGenerationRequest) msg.getSbom().getGenerationRequest()).getOperation().getId());
                break;
            default:
                break;
        }

        log.info(
                "Sending notification for finished SBOM generation (Generation request: '{}', type: '{}', SBOM id: '{}') using the AMQP producer",
                msg.getSbom().getGenerationRequest().getId(),
                msg.getSbom().getGenerationRequest().getType(),
                msg.getSbom().getId());

        try {
            emitter.get().send(Message.of(data, () -> {
                ackedMessages.incrementAndGet();
                lastMessageTime.set(Instant.now());
                log.debug("Notification for SBOM id '{}' was ACKed", msg.getSbom().getId());

                return CompletableFuture.completedFuture(null);
            }, reason -> {
                log.error("Notification for SBOM id '{}' was NACKed", msg.getSbom().getId());
                log.error("Got NACK", reason);

                nackedMessages.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }).addMetadata(metadataBuilder.build()));
        } catch (Exception e) {
            // The emitter buffer is full (e.g. the broker is unreachable or slow): drop the message instead of
            // blocking or throwing into the caller
            droppedMessages.incrementAndGet();
            log.warn(
                    "Dropped the notification for SBOM id '{}': the send failed locally ({} dropped in total): {}",
                    msg.getSbom().getId(),
                    droppedMessages.get(),
                    e.getMessage());
        }
    }

    public int getAckedMessages() {
        return ackedMessages.get();
    }

    public int getNackedMessages() {
        return nackedMessages.get();
    }

    public int getDroppedMessages() {
        return droppedMessages.get();
    }

    /**
     * When the last message was acknowledged by the broker. In-memory: resets on restart.
     *
     * @return the instant, or {@code null} when nothing was acknowledged yet
     */
    public Instant getLastMessageTime() {
        return lastMessageTime.get();
    }
}

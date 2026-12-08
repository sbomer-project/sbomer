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
package org.jboss.sbomer.service.feature.sbom.features.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.core.features.sbom.enums.GenerationResult;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventStatus;
import org.jboss.sbomer.core.features.sbom.utils.ObjectMapperProvider;
import org.jboss.sbomer.service.feature.sbom.k8s.model.SbomGenerationStatus;
import org.jboss.sbomer.service.feature.sbom.model.RequestEvent;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.jboss.sbomer.service.feature.sbom.service.RequestEventRepository;
import org.jboss.sbomer.service.feature.sbom.service.SbomGenerationRequestRepository;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.node.ObjectNode;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;

/**
 * The completion path for pending deliverable analyses (SBOMER-604, task 1.5, AC-011): an atomic claim that can only be
 * won once, keeping the stored configuration, and propagating the outcome to the request event.
 */
@QuarkusTest
class DeliverableAnalysisCompletionServiceIT {

    private static final String CONFIG_WITH_DELIVERABLES = """
            {
              "type": "operation",
              "apiVersion": "sbomer.jboss.org/v1alpha1",
              "operationId": "OPTEST",
              "product": {
                "generator": {
                  "type": "cyclonedx-operation"
                }
              },
              "deliverableUrls": ["https://example.com/deliverable.zip"]
            }""";

    @Inject
    DeliverableAnalysisCompletionService completionService;

    @Inject
    SbomGenerationRequestRepository requestRepository;

    @Inject
    RequestEventRepository requestEventRepository;

    private SbomGenerationRequest seedPendingRequest(String id) {
        return QuarkusTransaction.requiringNew().call(() -> {
            ObjectNode event = ObjectMapperProvider.json().createObjectNode();
            event.put(RequestEvent.EVENT_KEY_UMB_CONSUMER, "PNC");

            RequestEvent requestEvent = requestEventRepository
                    .createRequestEvent(RequestEventStatus.IN_PROGRESS, event, null);

            SbomGenerationRequest request = SbomGenerationRequest.builder()
                    .withId(id)
                    .withIdentifier("OPTEST")
                    .withType(GenerationRequestType.OPERATION)
                    .withStatus(SbomGenerationStatus.NO_OP)
                    .withConfig(org.jboss.sbomer.core.features.sbom.config.Config.fromString(CONFIG_WITH_DELIVERABLES))
                    .withRequest(requestEvent)
                    .build();

            return requestRepository.save(request);
        });
    }

    private SbomGenerationRequest reload(String id) {
        return QuarkusTransaction.requiringNew().call(() -> requestRepository.findById(id));
    }

    @Test
    void testCompleteSuccessKeepsTheStoredConfigAndMovesToNew() throws Exception {
        SbomGenerationRequest seeded = seedPendingRequest("SUCCESS1");

        boolean claimed = completionService.completeSuccess(seeded.getId());

        assertTrue(claimed);

        SbomGenerationRequest updated = reload(seeded.getId());
        assertEquals(SbomGenerationStatus.NEW, updated.getStatus());
        assertNotNull(updated.getReason());

        // The stored configuration is kept (D-018): the deliverable URLs and the product configuration survive
        assertEquals(
                ObjectMapperProvider.json().readTree(CONFIG_WITH_DELIVERABLES).get("deliverableUrls"),
                ObjectMapperProvider.json()
                        .readTree(ObjectMapperProvider.json().writeValueAsString(updated.getConfig()))
                        .get("deliverableUrls"));
        assertEquals(
                "cyclonedx-operation",
                ObjectMapperProvider.json()
                        .readTree(ObjectMapperProvider.json().writeValueAsString(updated.getConfig()))
                        .at("/product/generator/type")
                        .asText());

        // The request event reflects the in-progress state
        RequestEvent event = reload(seeded.getId()).getRequest();
        assertEquals(RequestEventStatus.IN_PROGRESS, event.getEventStatus());
    }

    @Test
    void testCompleteSuccessCanOnlyBeClaimedOnce() {
        SbomGenerationRequest seeded = seedPendingRequest("CLAIM1");

        assertTrue(completionService.completeSuccess(seeded.getId()));
        assertFalse(completionService.completeSuccess(seeded.getId()));
        assertFalse(completionService.completeFailure(seeded.getId(), "too late"));
    }

    @Test
    void testConcurrentClaimsResultInExactlyOneWinner() throws InterruptedException {
        SbomGenerationRequest seeded = seedPendingRequest("CLAIM2");

        int threads = 4;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger wins = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try {
                    start.await();
                    if (completionService.completeSuccess(seeded.getId())) {
                        wins.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    // Ignored
                } finally {
                    done.countDown();
                }
            }).start();
        }

        start.countDown();
        done.await();

        assertEquals(1, wins.get(), "Exactly one concurrent claim must win");
        assertEquals(SbomGenerationStatus.NEW, reload(seeded.getId()).getStatus());
    }

    @Test
    void testCompleteFailureFailsTheRequestAndTheEvent() {
        SbomGenerationRequest seeded = seedPendingRequest("FAIL1");

        boolean claimed = completionService
                .completeFailure(seeded.getId(), "Deliverable analyzer operation failed in PNC");

        assertTrue(claimed);

        SbomGenerationRequest updated = reload(seeded.getId());
        assertEquals(SbomGenerationStatus.FAILED, updated.getStatus());
        assertEquals(GenerationResult.ERR_GENERAL, updated.getResult());
        assertEquals("Deliverable analyzer operation failed in PNC", updated.getReason());

        RequestEvent event = updated.getRequest();
        assertEquals(RequestEventStatus.FAILED, event.getEventStatus());
    }

    @Test
    void testExpireFailsWithTheTimeoutReason() {
        SbomGenerationRequest seeded = seedPendingRequest("EXPIRE1");

        assertTrue(completionService.expire(seeded.getId(), Duration.ofHours(4)));

        SbomGenerationRequest updated = reload(seeded.getId());
        assertEquals(SbomGenerationStatus.FAILED, updated.getStatus());
        assertEquals("Deliverable analysis did not finish within PT4H", updated.getReason());
    }

    @Test
    void testFindPendingRequestsReturnsOnlyPendingOperationsOldestFirst() throws Exception {
        seedPendingRequest("BATCH_OLD");
        seedPendingRequest("BATCH_NEW");

        // Make BATCH_OLD the oldest
        QuarkusTransaction.requiringNew().run(() -> {
            SbomGenerationRequest.getEntityManager()
                    .createQuery("UPDATE SbomGenerationRequest r SET r.creationTime = :time WHERE r.id = :id")
                    .setParameter("time", java.time.Instant.now().minus(java.time.Duration.ofDays(1)))
                    .setParameter("id", "BATCH_OLD")
                    .executeUpdate();
        });

        List<SbomGenerationRequest> pending = completionService.findPendingRequests(50);

        assertTrue(pending.stream().anyMatch(r -> "BATCH_OLD".equals(r.getId())));
        assertTrue(pending.stream().anyMatch(r -> "BATCH_NEW".equals(r.getId())));

        List<SbomGenerationRequest> limited = completionService.findPendingRequests(1);
        assertEquals(1, limited.size());
        assertEquals("BATCH_OLD", limited.get(0).getId());
    }
}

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
package org.jboss.sbomer.service.feature.sbom.errata.event.release;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.jboss.sbomer.core.config.request.ErrataAdvisoryRequestConfig;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventStatus;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventType;
import org.jboss.sbomer.core.features.sbom.utils.ObjectMapperProvider;
import org.jboss.sbomer.core.test.TestResources;
import org.jboss.sbomer.service.feature.sbom.errata.ErrataClient;
import org.jboss.sbomer.service.feature.sbom.errata.dto.Errata;
import org.jboss.sbomer.service.feature.sbom.errata.event.comment.RequestEventStatusUpdateEvent;
import org.jboss.sbomer.service.feature.sbom.errata.event.util.MdcEventWrapper;
import org.jboss.sbomer.service.feature.sbom.model.RequestEvent;
import org.jboss.sbomer.service.feature.sbom.service.AdvisoryService;
import org.jboss.sbomer.service.rest.otel.TracingRestClient;
import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectMock;
import jakarta.inject.Inject;

/**
 * The release chain for SHIPPED_LIVE advisories (SBOMer-605, FR-2.2/2.2b/2.6): when the build manifests of a request
 * event marked with {@code chain_release=pending} reach a final state, the listener either triggers the release
 * generation through a child request event (SUCCESS) or skips it with an explanatory reason (FAILED). The pessimistic
 * lock guarantees the chain fires at most once.
 */
@QuarkusTest
@TestProfile(TestUmbProfile.class)
class AdvisoryReleaseChainListenerIT {

    private static final String ADVISORY_ID = "139856";

    @Inject
    AdvisoryReleaseChainListener listener;

    @InjectMock
    AdvisoryService advisoryService;

    @InjectMock
    @TracingRestClient
    ErrataClient errataClient;

    @BeforeEach
    void setUp() throws IOException {
        Errata shippedLive = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_SHIPPED_LIVE.json"), Errata.class);
        when(errataClient.getErratum(ADVISORY_ID)).thenReturn(shippedLive);
    }

    private RequestEvent seedPendingChainEvent(String suffix) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Map<String, Object> event = new HashMap<>();
            event.put("method", "POST");
            event.put("address", "/api/v1beta1/generations");
            event.put(RequestEvent.EVENT_KEY_CHAIN_RELEASE, RequestEvent.CHAIN_RELEASE_PENDING);
            event.put(RequestEvent.EVENT_KEY_CHAIN_RELEASE_REASON, RequestEvent.CHAIN_RELEASE_REASON_NO_PRIOR_BUILDS);

            RequestEvent requestEvent = RequestEvent.createNew(
                    ErrataAdvisoryRequestConfig.builder().withAdvisoryId(ADVISORY_ID).build(),
                    RequestEventType.REST,
                    event);
            requestEvent.setEventStatus(RequestEventStatus.IN_PROGRESS);
            return requestEvent.save();
        });
    }

    private static MdcEventWrapper completionEvent(RequestEvent event, RequestEventStatus status) {
        return new MdcEventWrapper(
                RequestEventStatusUpdateEvent.builder()
                        .withRequestEventId(event.getId())
                        .withRequestEventConfig(event.getRequestConfig())
                        .withRequestEventStatus(status)
                        .build(),
                null);
    }

    private RequestEvent reload(RequestEvent event) {
        return QuarkusTransaction.requiringNew().call(() -> RequestEvent.findById(event.getId()));
    }

    private JsonNode eventJson(RequestEvent event) {
        return reload(event).getEvent();
    }

    @Test
    void testSuccessfulBuildsTriggerTheChainedRelease() {
        RequestEvent parent = seedPendingChainEvent("success");

        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.SUCCESS));

        // The child request event is created and the release generation is triggered with it
        verify(advisoryService, timeout(5000)).generateFromAdvisory(
                argThat(
                        child -> child != null
                                && RequestEvent.CHAIN_RELEASE_ORIGIN
                                        .equals(child.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_ORIGIN).asText())
                                && parent.getId()
                                        .equals(child.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_FROM).asText())
                                && ADVISORY_ID.equals(
                                        ((ErrataAdvisoryRequestConfig) child.getRequestConfig()).getAdvisoryId())));

        // The parent is marked as triggered, pointing at the child
        JsonNode parentEvent = eventJson(parent);
        assertEquals(
                RequestEvent.CHAIN_RELEASE_TRIGGERED,
                parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        assertTrue(!parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE_CHILD).asText("").isBlank());
    }

    @Test
    void testFailedBuildsSkipTheChainWithAReason() {
        RequestEvent parent = seedPendingChainEvent("failed");

        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.FAILED));

        JsonNode parentEvent = eventJson(parent);
        assertEquals(
                RequestEvent.CHAIN_RELEASE_SKIPPED,
                parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        assertTrue(
                reload(parent).getReason().contains(RequestEvent.CHAIN_RELEASE_SKIP_BUILD_FAILED),
                "The reason should explain why the release was skipped");
        verify(advisoryService, org.mockito.Mockito.never()).generateFromAdvisory(any());
    }

    @Test
    void testAdvisoryNoLongerShippedLiveSkipsTheChain() throws IOException {
        Errata qe = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_QE.json"), Errata.class);
        when(errataClient.getErratum(ADVISORY_ID)).thenReturn(qe);

        RequestEvent parent = seedPendingChainEvent("notlive");

        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.SUCCESS));

        JsonNode parentEvent = eventJson(parent);
        assertEquals(
                RequestEvent.CHAIN_RELEASE_SKIPPED,
                parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        verify(advisoryService, org.mockito.Mockito.never()).generateFromAdvisory(any());
    }

    @Test
    void testFailedChainedTriggerMarksTheChildAsFailed() {
        RequestEvent parent = seedPendingChainEvent("triggerfail");

        when(advisoryService.generateFromAdvisory(any())).thenThrow(new RuntimeException("boom"));

        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.SUCCESS));

        // The parent points at the child request event
        JsonNode parentEvent = eventJson(parent);
        String childId = parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE_CHILD).asText();
        assertEquals(
                RequestEvent.CHAIN_RELEASE_TRIGGERED,
                parentEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        assertFalse(childId.isBlank());

        // The failed generation start is recorded on the child instead of being swallowed by the executor
        await().atMost(java.time.Duration.ofSeconds(5)).until(() -> {
            RequestEvent child = QuarkusTransaction.requiringNew().call(() -> RequestEvent.findById(childId));
            return child != null && RequestEventStatus.FAILED.equals(child.getEventStatus());
        });

        RequestEvent child = QuarkusTransaction.requiringNew().call(() -> RequestEvent.findById(childId));
        assertTrue(
                child.getReason().contains(RequestEvent.CHAIN_RELEASE_CHILD_TRIGGER_FAILED),
                "The reason should explain that the chained generation could not be triggered");
        assertTrue(child.getReason().contains("boom"), "The reason should include the underlying failure");
    }

    @Test
    void testChainFiresAtMostOnce() {
        RequestEvent parent = seedPendingChainEvent("duplicate");

        AtomicInteger children = new AtomicInteger(0);
        when(advisoryService.generateFromAdvisory(any())).thenAnswer(invocation -> {
            children.incrementAndGet();
            return java.util.Collections.emptyList();
        });

        // The completion event fires twice on the same thread; the second handling must be a no-op, so exactly
        // one chained release generation is triggered. (Concurrent observation by multiple pods is guarded by the
        // pessimistic lock in transition(), which is repository/infrastructure behavior rather than code under test.)
        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.SUCCESS));
        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.SUCCESS));

        await().atMost(java.time.Duration.ofSeconds(5)).until(() -> children.get() >= 1);

        // Wait for the second handling to settle, then assert exactly one child generation was triggered
        org.awaitility.Awaitility.await()
                .during(1, java.util.concurrent.TimeUnit.SECONDS)
                .atMost(5, java.util.concurrent.TimeUnit.SECONDS)
                .until(() -> true);

        verify(advisoryService, timeout(5000).times(1)).generateFromAdvisory(any());
        assertEquals(
                RequestEvent.CHAIN_RELEASE_TRIGGERED,
                eventJson(parent).path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
    }

    @Test
    void testNonAdvisoryEventsAreIgnored() {
        RequestEvent parent = seedPendingChainEvent("other");

        MdcEventWrapper wrapper = new MdcEventWrapper(
                RequestEventStatusUpdateEvent.builder()
                        .withRequestEventId(parent.getId())
                        .withRequestEventConfig(
                                org.mockito.Mockito
                                        .mock(org.jboss.sbomer.core.config.request.PncBuildRequestConfig.class))
                        .withRequestEventStatus(RequestEventStatus.SUCCESS)
                        .build(),
                null);

        listener.onRequestEventStatusUpdate(wrapper);

        // Still pending: nothing happened
        assertEquals(
                RequestEvent.CHAIN_RELEASE_PENDING,
                eventJson(parent).path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        verify(advisoryService, org.mockito.Mockito.never()).generateFromAdvisory(any());
    }

    @Test
    void testNonFinalStatusesAreIgnored() {
        RequestEvent parent = seedPendingChainEvent("inprogress");

        listener.onRequestEventStatusUpdate(completionEvent(parent, RequestEventStatus.IN_PROGRESS));

        assertEquals(
                RequestEvent.CHAIN_RELEASE_PENDING,
                eventJson(parent).path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        verify(advisoryService, org.mockito.Mockito.never()).generateFromAdvisory(any());
    }
}

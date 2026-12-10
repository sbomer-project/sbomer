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

import java.util.HashMap;
import java.util.Map;

import org.eclipse.microprofile.context.ManagedExecutor;
import org.jboss.sbomer.core.config.request.ErrataAdvisoryRequestConfig;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventStatus;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventType;
import org.jboss.sbomer.service.feature.sbom.errata.ErrataClient;
import org.jboss.sbomer.service.feature.sbom.errata.dto.Errata;
import org.jboss.sbomer.service.feature.sbom.errata.dto.enums.ErrataStatus;
import org.jboss.sbomer.service.feature.sbom.errata.event.comment.RequestEventStatusUpdateEvent;
import org.jboss.sbomer.service.feature.sbom.errata.event.util.MdcEventWrapper;
import org.jboss.sbomer.service.feature.sbom.model.RequestEvent;
import org.jboss.sbomer.service.feature.sbom.service.AdvisoryService;
import org.jboss.sbomer.service.feature.sbom.service.RequestEventRepository;
import org.jboss.sbomer.service.rest.otel.TracingRestClient;

import com.fasterxml.jackson.databind.JsonNode;

import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.ObservesAsync;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import lombok.extern.slf4j.Slf4j;

/**
 * Chains release manifests after build manifests for SHIPPED_LIVE advisories (SBOMer-605, FR-2.2).
 *
 * <p>
 * When an advisory request event was marked with {@code chain_release=pending} (build manifests were created for a
 * SHIPPED_LIVE advisory, either because none existed yet or because of {@code forceBuild}), this listener waits for the
 * request to reach a final state:
 *
 * <ul>
 * <li><b>SUCCESS</b>: a child request event is created ({@code origin=chained-release}, {@code chained_from} pointing
 * at the parent) and the advisory generation is triggered again asynchronously. The successful build records now exist,
 * so the advisory takes the release-manifest path. If starting the chained generation fails, the child request event is
 * marked FAILED with the reason.
 * <li><b>FAILED</b>: the chain is marked {@code skipped} with an explanatory reason (FR-2.2b), no release manifests are
 * generated.</li>
 * </ul>
 *
 * <p>
 * The transition runs in a {@code REQUIRES_NEW} transaction holding a pessimistic write lock on the request event and
 * flips {@code chain_release} away from {@code pending} inside that lock, so the release is triggered at most once per
 * request event, even if the completion event fires multiple times or several pods observe it (FR-2.6). If starting the
 * chained generation fails, the child request event is marked {@code FAILED} with the reason; the parent already reads
 * {@code triggered} at that point, so the failure is recorded for inspection.
 */
@ApplicationScoped
@Unremovable
@Slf4j
public class AdvisoryReleaseChainListener {

    @Inject
    RequestEventRepository requestEventRepository;

    @Inject
    AdvisoryService advisoryService;

    @Inject
    @TracingRestClient
    ErrataClient errataClient;

    @Inject
    ManagedExecutor managedExecutor;

    public void onRequestEventStatusUpdate(@ObservesAsync MdcEventWrapper wrapper) {
        Object payload = wrapper.getPayload();

        if (!(payload instanceof RequestEventStatusUpdateEvent event)) {
            return;
        }

        if (!(event.getRequestEventConfig() instanceof ErrataAdvisoryRequestConfig advisoryConfig)) {
            // Only advisory requests can chain release manifests
            return;
        }

        // Cheap unlocked check first, so the common case (not a chain) makes no Errata call at all
        if (!isChainPending(event.getRequestEventId())) {
            return;
        }

        // The advisory may have changed state since the build manifests were requested. The Errata call is made
        // outside of any transaction; the state is re-checked under the lock in transition(...)
        boolean stillShippedLive = isStillShippedLive(advisoryConfig.getAdvisoryId());

        String childId = transition(event.getRequestEventId(), event.getRequestEventStatus(), stillShippedLive);

        if (childId == null) {
            return;
        }

        // Trigger the release generation outside of the transaction: Errata calls and generation creation must
        // happen after the chain state is committed
        managedExecutor.execute(() -> {
            try {
                RequestEvent child = findRequestEvent(childId);

                if (child == null) {
                    log.error(
                            "Chained release request event '{}' could not be found, not triggering the generation; the parent chain state may need manual attention",
                            childId);
                    return;
                }

                log.info("Triggering the chained release generation for advisory request event '{}'", childId);

                advisoryService.generateFromAdvisory(child);
            } catch (Exception e) {
                log.error("Failed to trigger the chained release generation for request event '{}'", childId, e);
                // The child is marked failed with the reason so the failed generation start is
                // visible instead of silently lost
                markChildFailed(childId, RequestEvent.CHAIN_RELEASE_CHILD_TRIGGER_FAILED + ": " + e.getMessage());
            }
        });
    }

    @Transactional(value = TxType.SUPPORTS)
    boolean isChainPending(String requestEventId) {
        RequestEvent requestEvent = requestEventRepository.findById(requestEventId);

        if (requestEvent == null || requestEvent.getEvent() == null) {
            return false;
        }

        return RequestEvent.CHAIN_RELEASE_PENDING
                .equals(requestEvent.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText(null));
    }

    private boolean isStillShippedLive(String advisoryId) {
        try {
            Errata erratum = errataClient.getErratum(advisoryId);

            if (erratum == null || erratum.getDetails().isEmpty()) {
                log.warn(
                        "Could not re-check the state of advisory '{}', assuming it is still SHIPPED_LIVE",
                        advisoryId);
                return true;
            }

            return ErrataStatus.SHIPPED_LIVE.equals(erratum.getDetails().get().getStatus());
        } catch (Exception e) {
            // A transient Errata error should not block the chain; the child generation re-checks anyway
            log.warn(
                    "Could not re-check the state of advisory '{}': {}. Assuming it is still SHIPPED_LIVE",
                    advisoryId,
                    e.getMessage());
            return true;
        }
    }

    @Transactional(value = TxType.REQUIRES_NEW)
    String transition(String requestEventId, RequestEventStatus status, boolean stillShippedLive) {
        RequestEvent requestEvent = RequestEvent.findById(requestEventId, LockModeType.PESSIMISTIC_WRITE); // NOSONAR

        if (requestEvent == null) {
            log.warn("Request event '{}' was not found, cannot handle the release chain", requestEventId);
            return null;
        }

        JsonNode eventNode = requestEvent.getEvent();

        if (eventNode == null || !RequestEvent.CHAIN_RELEASE_PENDING
                .equals(eventNode.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText(null))) {
            // Not a chain, or already handled
            return null;
        }

        if (status == RequestEventStatus.FAILED) {
            requestEventRepository.updateRequestEvent(
                    requestEvent,
                    null,
                    Map.of(RequestEvent.EVENT_KEY_CHAIN_RELEASE, RequestEvent.CHAIN_RELEASE_SKIPPED),
                    appendReason(requestEvent.getReason(), RequestEvent.CHAIN_RELEASE_SKIP_BUILD_FAILED));

            log.info(
                    "Build manifest generation for advisory request event '{}' failed, release manifests will not be generated",
                    requestEventId);
            return null;
        }

        if (status != RequestEventStatus.SUCCESS) {
            // Not a final state we act on
            return null;
        }

        if (!stillShippedLive) {
            requestEventRepository.updateRequestEvent(
                    requestEvent,
                    null,
                    Map.of(RequestEvent.EVENT_KEY_CHAIN_RELEASE, RequestEvent.CHAIN_RELEASE_SKIPPED),
                    RequestEvent.CHAIN_RELEASE_SKIP_NO_LONGER_SHIPPED_LIVE);

            log.info(
                    "Advisory of request event '{}' is no longer SHIPPED_LIVE, release manifests will not be generated",
                    requestEventId);
            return null;
        }

        // Create the child request event that will generate the release manifests
        Map<String, Object> childEvent = new HashMap<>();
        childEvent.put(RequestEvent.EVENT_KEY_CHAIN_ORIGIN, RequestEvent.CHAIN_RELEASE_ORIGIN);
        childEvent.put(RequestEvent.EVENT_KEY_CHAIN_FROM, requestEvent.getId());

        // Copy the REST context keys from the parent, so the chain stays traceable
        copyIfPresent(eventNode, childEvent, RequestEvent.EVENT_KEY_REST_METHOD);
        copyIfPresent(eventNode, childEvent, RequestEvent.EVENT_KEY_REST_ADDRESS);
        copyIfPresent(eventNode, childEvent, RequestEvent.EVENT_KEY_REST_USERNAME);

        RequestEvent child = RequestEvent
                .createNew(
                        ErrataAdvisoryRequestConfig.builder()
                                .withAdvisoryId(
                                        ((ErrataAdvisoryRequestConfig) requestEvent.getRequestConfig()).getAdvisoryId())
                                .build(),
                        RequestEventType.REST,
                        childEvent);
        child.save();

        // Mark the parent as triggered, pointing at the child
        requestEventRepository.updateRequestEvent(
                requestEvent,
                null,
                Map.of(
                        RequestEvent.EVENT_KEY_CHAIN_RELEASE,
                        RequestEvent.CHAIN_RELEASE_TRIGGERED,
                        RequestEvent.EVENT_KEY_CHAIN_RELEASE_CHILD,
                        child.getId()),
                null);

        log.info(
                "Build manifests for advisory request event '{}' finished successfully, chained release generation triggered as request event '{}'",
                requestEventId,
                child.getId());

        return child.getId();
    }

    /**
     * Marks the chained child request event as {@code FAILED} with the given reason, so a failed generation start is
     * inspectable and does not silently disappear.
     */
    @Transactional(value = TxType.REQUIRES_NEW)
    void markChildFailed(String childId, String reason) {
        try {
            RequestEvent child = requestEventRepository.findById(childId);

            if (child == null) {
                log.warn("Chained release request event '{}' was not found, cannot mark it as failed", childId);
                return;
            }

            requestEventRepository.updateRequestEvent(child, RequestEventStatus.FAILED, Map.of(), reason);
        } catch (Exception e) {
            log.error("Failed to mark chained release request event '{}' as failed", childId, e);
        }
    }

    @Transactional(value = TxType.REQUIRES_NEW)
    RequestEvent findRequestEvent(String id) {
        return requestEventRepository.findById(id);
    }

    private static void copyIfPresent(JsonNode eventNode, Map<String, Object> target, String key) {
        JsonNode value = eventNode.get(key);
        if (value != null && !value.isNull()) {
            target.put(key, value.asText());
        }
    }

    private static String appendReason(String currentReason, String addition) {
        if (currentReason == null || currentReason.isBlank()) {
            return addition;
        }
        return currentReason + "; " + addition;
    }
}

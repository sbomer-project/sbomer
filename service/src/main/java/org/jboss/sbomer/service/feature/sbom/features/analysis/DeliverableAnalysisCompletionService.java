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

import java.util.List;

import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.core.features.sbom.enums.GenerationResult;
import org.jboss.sbomer.service.feature.sbom.k8s.model.SbomGenerationStatus;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.jboss.sbomer.service.feature.sbom.service.SbomGenerationRequestRepository;

import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import lombok.extern.slf4j.Slf4j;

/**
 * The single completion path for pending PNC deliverable analyses ({@code SbomGenerationRequest} rows with
 * {@code type=OPERATION} and {@code status=NO_OP}), used by both the {@link DeliverableAnalysisPoller} and the UMB
 * notification handler (SBOMER-604, FR-1.6, D-016/D-018).
 *
 * <p>
 * Completion is an <b>atomic claim</b>: a conditional {@code UPDATE ... WHERE status = NO_OP} in its own transaction.
 * Only the first caller wins; every other caller (a concurrent poll cycle, a UMB message arriving at the same time,
 * another replica) is a logged no-op. This is portable (H2 and PostgreSQL) and guarantees a generation is never
 * duplicated (AC-011).
 *
 * <p>
 * On success the pending request keeps its <b>stored configuration</b> (deliverable URLs and product processors) and
 * moves to {@link SbomGenerationStatus#NEW}, from where the regular {@code GenerationRequestScheduler} picks it up —
 * the concurrency limits apply and no ConfigMap is created directly.
 */
@ApplicationScoped
@Unremovable
@Slf4j
public class DeliverableAnalysisCompletionService {

    @Inject
    SbomGenerationRequestRepository repository;

    /**
     * Fetches a batch of pending analysis requests, oldest first.
     *
     * @param limit the maximum number of requests to return
     * @return the pending requests
     */
    @Transactional(value = TxType.REQUIRES_NEW)
    public List<SbomGenerationRequest> findPendingRequests(int limit) {
        return SbomGenerationRequest
                .find(
                        "type = ?1 and status = ?2 order by creationTime asc",
                        GenerationRequestType.OPERATION,
                        SbomGenerationStatus.NO_OP)
                .range(0, limit - 1)
                .list();
    }

    /**
     * Completes a pending analysis successfully: claims it atomically and moves it to {@link SbomGenerationStatus#NEW}
     * with its stored configuration, for the scheduler to pick up.
     *
     * @param pendingRequestId the id of the pending {@link SbomGenerationRequest}
     * @return {@code true} when this call claimed and completed the request; {@code false} when it was already
     *         completed by someone else
     */
    @Transactional(value = TxType.REQUIRES_NEW)
    public boolean completeSuccess(String pendingRequestId) {
        int claimed = claim(pendingRequestId, SbomGenerationStatus.NEW, null, null);

        if (claimed == 0) {
            log.debug(
                    "Pending analysis request '{}' was already completed by someone else, skipping",
                    pendingRequestId);
            return false;
        }

        SbomGenerationRequest request = SbomGenerationRequest.findById(pendingRequestId); // NOSONAR
        request.setReason("Deliverable analyzer operation completed");

        // The scheduler takes it from here; the request event reflects the new in-progress state
        SbomGenerationRequest.updateRequestEventStatus(request);
        repository.save(request);

        log.info("Completed pending deliverable analysis request '{}', it will be scheduled", pendingRequestId);
        return true;
    }

    /**
     * Fails a pending analysis with the given reason: claims it atomically and moves it to
     * {@link SbomGenerationStatus#FAILED}.
     *
     * @param pendingRequestId the id of the pending {@link SbomGenerationRequest}
     * @param reason the failure reason
     * @return {@code true} when this call claimed and failed the request; {@code false} when it was already completed
     *         by someone else
     */
    @Transactional(value = TxType.REQUIRES_NEW)
    public boolean completeFailure(String pendingRequestId, String reason) {
        int claimed = claim(pendingRequestId, SbomGenerationStatus.FAILED, GenerationResult.ERR_GENERAL, reason);

        if (claimed == 0) {
            log.debug(
                    "Pending analysis request '{}' was already completed by someone else, skipping",
                    pendingRequestId);
            return false;
        }

        SbomGenerationRequest request = SbomGenerationRequest.findById(pendingRequestId); // NOSONAR

        // Propagate the failure to the request event
        SbomGenerationRequest.updateRequestEventStatus(request);
        repository.save(request);

        log.info("Failed pending deliverable analysis request '{}': {}", pendingRequestId, reason);
        return true;
    }

    /**
     * Fails a pending analysis that did not finish within the timeout.
     *
     * @param pendingRequestId the id of the pending {@link SbomGenerationRequest}
     * @param timeout the timeout that was exceeded
     * @return {@code true} when this call claimed and failed the request; {@code false} when it was already completed
     *         by someone else
     */
    @Transactional(value = TxType.REQUIRES_NEW)
    public boolean expire(String pendingRequestId, java.time.Duration timeout) {
        return completeFailure(pendingRequestId, "Deliverable analysis did not finish within " + timeout);
    }

    /**
     * Atomically claims a pending request with a conditional update, checking the number of updated rows.
     *
     * @param pendingRequestId the id of the pending request
     * @param newStatus the status to move it to
     * @param result the result to set, or {@code null} to leave unchanged
     * @param reason the reason to set, or {@code null} to leave unchanged
     * @return the number of updated rows: 1 means claimed, 0 means someone else completed it first
     */
    private int claim(String pendingRequestId, SbomGenerationStatus newStatus, GenerationResult result, String reason) {
        String query = "UPDATE SbomGenerationRequest r SET r.status = :newStatus, r.reason = :reason"
                + (result != null ? ", r.result = :result" : "") + " WHERE r.id = :id AND r.status = :pendingStatus";

        jakarta.persistence.Query update = SbomGenerationRequest.getEntityManager()
                .createQuery(query)
                .setParameter("newStatus", newStatus)
                .setParameter("reason", reason)
                .setParameter("id", pendingRequestId)
                .setParameter("pendingStatus", SbomGenerationStatus.NO_OP);

        if (result != null) {
            update.setParameter("result", result);
        }

        return update.executeUpdate();
    }
}

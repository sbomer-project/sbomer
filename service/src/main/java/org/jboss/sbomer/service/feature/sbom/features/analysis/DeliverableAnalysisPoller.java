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

import java.time.Instant;
import java.util.List;

import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.pnc.api.enums.OperationResult;
import org.jboss.pnc.api.enums.ProgressStatus;
import org.jboss.pnc.dto.DeliverableAnalyzerOperation;
import org.jboss.sbomer.core.errors.NotFoundException;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.jboss.sbomer.service.leader.LeaderManager;
import org.jboss.sbomer.service.pnc.PncClient;

import io.quarkus.arc.Unremovable;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

/**
 * Polls PNC for deliverable analyses that SBOMer started and completes them without relying on UMB messages
 * (SBOMER-604, FR-1.6, D-005/D-016).
 *
 * <p>
 * Only the leader runs the poller. Each cycle checks a batch of pending requests ({@code OPERATION} + {@code NO_OP}):
 * finished-successful analyses move to the scheduler (via {@link DeliverableAnalysisCompletionService}),
 * finished-failed and unknown operations are failed, and anything pending for longer than the configured timeout is
 * expired. PNC is called through a non-retrying client method so a single cycle stays bounded;
 * {@code concurrentExecution = SKIP} prevents overlapping cycles.
 */
@ApplicationScoped
@Unremovable
@Slf4j
public class DeliverableAnalysisPoller {

    @Inject
    AnalysisPollerConfig config;

    @Inject
    LeaderManager leaderManager;

    @Inject
    DeliverableAnalysisCompletionService completionService;

    @Inject
    @RestClient
    PncClient pncClient;

    @Scheduled(
            every = "${sbomer.service.analysis-poller.interval:30s}",
            delay = 1,
            delayUnit = java.util.concurrent.TimeUnit.MINUTES,
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void poll() {
        if (!config.enabled()) {
            log.debug("Deliverable analysis poller is disabled");
            return;
        }

        if (!leaderManager.isLeader()) {
            log.debug("Current instance is not the leader, skipping deliverable analysis polling");
            return;
        }

        // PNC calls are made outside any database transaction; each completion opens its own short transaction
        List<SbomGenerationRequest> pending = completionService.findPendingRequests(config.batchSize());

        if (pending.isEmpty()) {
            log.debug("No pending deliverable analysis requests");
            return;
        }

        int completed = 0;
        int failed = 0;
        int expired = 0;

        for (SbomGenerationRequest request : pending) {
            try {
                if (request.getCreationTime().isBefore(Instant.now().minus(config.timeout()))) {
                    if (completionService.expire(request.getId(), config.timeout())) {
                        expired++;
                    }
                    continue;
                }

                DeliverableAnalyzerOperation operation;

                try {
                    operation = pncClient.getDeliverableAnalyzerOperationOnce(request.getIdentifier());
                } catch (NotFoundException e) {
                    if (completionService.completeFailure(
                            request.getId(),
                            "Deliverable analyzer operation '" + request.getIdentifier() + "' not found in PNC")) {
                        failed++;
                    }
                    continue;
                } catch (Exception e) {
                    // A transient PNC error: leave it for the next cycle, the timeout still applies
                    log.warn(
                            "Could not check deliverable analyzer operation '{}' for pending request '{}': {}. Will retry on the next cycle",
                            request.getIdentifier(),
                            request.getId(),
                            e.getMessage());
                    continue;
                }

                if (operation == null || !ProgressStatus.FINISHED.equals(operation.getProgressStatus())) {
                    // Still in progress
                    continue;
                }

                if (OperationResult.SUCCESSFUL.equals(operation.getResult())) {
                    if (completionService.completeSuccess(request.getId())) {
                        completed++;
                    }
                } else {
                    if (completionService.completeFailure(
                            request.getId(),
                            "Deliverable analyzer operation '" + request.getIdentifier() + "' finished with result "
                                    + operation.getResult())) {
                        failed++;
                    }
                }
            } catch (Exception e) {
                // Never let one request break the whole cycle
                log.warn("Failed to handle pending deliverable analysis request '{}'", request.getId(), e);
            }
        }

        int checked = pending.size();
        if (completed + failed + expired > 0) {
            log.info(
                    "Deliverable analysis poller cycle: checked={}, completed={}, failed={}, expired={}",
                    checked,
                    completed,
                    failed,
                    expired);
        } else {
            log.debug("Deliverable analysis poller cycle: checked={}, nothing changed", checked);
        }
    }
}

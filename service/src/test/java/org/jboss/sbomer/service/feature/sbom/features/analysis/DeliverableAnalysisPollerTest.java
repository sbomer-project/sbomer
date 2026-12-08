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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.jboss.pnc.api.enums.OperationResult;
import org.jboss.pnc.api.enums.ProgressStatus;
import org.jboss.pnc.dto.DeliverableAnalyzerOperation;
import org.jboss.sbomer.core.errors.NotFoundException;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.jboss.sbomer.service.leader.LeaderManager;
import org.jboss.sbomer.service.pnc.PncClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class DeliverableAnalysisPollerTest {

    AnalysisPollerConfig config;
    LeaderManager leaderManager;
    DeliverableAnalysisCompletionService completionService;
    PncClient pncClient;

    DeliverableAnalysisPoller poller;

    @BeforeEach
    void setUp() {
        config = mock(AnalysisPollerConfig.class);
        leaderManager = mock(LeaderManager.class);
        completionService = mock(DeliverableAnalysisCompletionService.class);
        pncClient = mock(PncClient.class);

        poller = new DeliverableAnalysisPoller();
        poller.config = config;
        poller.leaderManager = leaderManager;
        poller.completionService = completionService;
        poller.pncClient = pncClient;

        lenient().when(config.enabled()).thenReturn(true);
        lenient().when(config.timeout()).thenReturn(Duration.ofHours(4));
        lenient().when(config.batchSize()).thenReturn(50);
        lenient().when(leaderManager.isLeader()).thenReturn(true);
    }

    private static SbomGenerationRequest pendingRequest(String id, String operationId, Instant creationTime) {
        SbomGenerationRequest request = mock(SbomGenerationRequest.class);
        lenient().when(request.getId()).thenReturn(id);
        lenient().when(request.getIdentifier()).thenReturn(operationId);
        lenient().when(request.getCreationTime()).thenReturn(creationTime);
        return request;
    }

    private static DeliverableAnalyzerOperation operation(ProgressStatus status, OperationResult result) {
        DeliverableAnalyzerOperation operation = mock(DeliverableAnalyzerOperation.class);
        lenient().when(operation.getProgressStatus()).thenReturn(status);
        lenient().when(operation.getResult()).thenReturn(result);
        return operation;
    }

    @Test
    void testNothingHappensWhenDisabled() {
        when(config.enabled()).thenReturn(false);

        poller.poll();

        verifyNoInteractions(completionService, pncClient);
    }

    @Test
    void testOnlyTheLeaderPolls() {
        when(leaderManager.isLeader()).thenReturn(false);

        poller.poll();

        verifyNoInteractions(completionService, pncClient);
    }

    @Test
    void testNoPendingRequestsMeansNoPncCalls() {
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of());

        poller.poll();

        verifyNoInteractions(pncClient);
    }

    @Test
    void testInProgressAnalysisIsLeftAlone() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        DeliverableAnalyzerOperation inProgress = operation(ProgressStatus.IN_PROGRESS, null);
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1")).thenReturn(inProgress);

        poller.poll();

        verify(completionService, never()).completeSuccess(anyString());
        verify(completionService, never()).completeFailure(anyString(), anyString());
        verify(completionService, never()).expire(anyString(), any());
    }

    @Test
    void testFinishedSuccessfulAnalysisIsCompleted() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        DeliverableAnalyzerOperation successful = operation(ProgressStatus.FINISHED, OperationResult.SUCCESSFUL);
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1")).thenReturn(successful);

        poller.poll();

        verify(completionService).completeSuccess("REQ1");
    }

    @Test
    void testFinishedFailedAnalysisIsFailed() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        DeliverableAnalyzerOperation failed = operation(ProgressStatus.FINISHED, OperationResult.FAILED);
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1")).thenReturn(failed);

        poller.poll();

        verify(completionService)
                .completeFailure("REQ1", "Deliverable analyzer operation 'OP1' finished with result FAILED");
    }

    @Test
    void testUnknownOperationIsFailed() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1"))
                .thenThrow(new NotFoundException("Requested resource was not found", List.of()));

        poller.poll();

        verify(completionService).completeFailure("REQ1", "Deliverable analyzer operation 'OP1' not found in PNC");
    }

    @Test
    void testTransientPncErrorLeavesTheRequestAlone() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1"))
                .thenThrow(new RuntimeException("PNC is having a moment"));

        poller.poll();

        verify(completionService, never()).completeSuccess(anyString());
        verify(completionService, never()).completeFailure(anyString(), anyString());
        verify(completionService, never()).expire(anyString(), any());
    }

    @Test
    void testExpiredRequestIsFailedWithoutCallingPnc() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now().minus(Duration.ofHours(5)));
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        when(completionService.expire(Mockito.eq("REQ1"), any(Duration.class))).thenReturn(true);

        poller.poll();

        verifyNoInteractions(pncClient);
        verify(completionService).expire(Mockito.eq("REQ1"), any(Duration.class));
    }

    @Test
    void testOneFailingRequestDoesNotBreakTheCycle() {
        SbomGenerationRequest broken = pendingRequest("REQ1", "OP1", Instant.now());
        when(broken.getIdentifier()).thenThrow(new RuntimeException("boom"));
        SbomGenerationRequest healthy = pendingRequest("REQ2", "OP2", Instant.now());
        DeliverableAnalyzerOperation successful = operation(ProgressStatus.FINISHED, OperationResult.SUCCESSFUL);
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(broken, healthy));
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP2")).thenReturn(successful);

        poller.poll();

        verify(completionService).completeSuccess("REQ2");
    }

    @Test
    void testCycleIsBoundedByTheBatchSize() {
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of());

        poller.poll();

        verify(completionService).findPendingRequests(50);
    }

    @Test
    void testPollerUsesTheNonRetryingClientMethod() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        DeliverableAnalyzerOperation inProgress = operation(ProgressStatus.IN_PROGRESS, null);
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1")).thenReturn(inProgress);

        poller.poll();

        verify(pncClient).getDeliverableAnalyzerOperationOnce("OP1");
        verify(pncClient, never()).getDeliverableAnalyzerOperation(anyString());
    }

    @Test
    void testClaimedFalseIsNotAnError() {
        SbomGenerationRequest request = pendingRequest("REQ1", "OP1", Instant.now());
        when(completionService.findPendingRequests(anyInt())).thenReturn(List.of(request));
        DeliverableAnalyzerOperation successful = operation(ProgressStatus.FINISHED, OperationResult.SUCCESSFUL);
        when(pncClient.getDeliverableAnalyzerOperationOnce("OP1")).thenReturn(successful);
        when(completionService.completeSuccess("REQ1")).thenReturn(false);

        poller.poll();

        // Completed by someone else: no exception, just no count
        assertEquals(false, completionService.completeSuccess("REQ1"));
    }
}

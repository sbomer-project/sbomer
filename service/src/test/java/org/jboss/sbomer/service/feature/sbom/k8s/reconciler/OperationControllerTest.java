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
package org.jboss.sbomer.service.feature.sbom.k8s.reconciler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

import java.util.List;

import org.jboss.sbomer.core.features.sbom.config.OperationConfig;
import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.service.feature.sbom.k8s.model.GenerationRequest;
import org.jboss.sbomer.service.feature.sbom.k8s.model.GenerationRequestBuilder;
import org.jboss.sbomer.service.feature.sbom.k8s.model.SbomGenerationStatus;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;

/**
 * D-018B: an OPERATION generation request whose configuration already contains the deliverable URLs (an analysis SBOMer
 * started itself, completed by the poller or a UMB message) skips the initialization phase, because no init TaskRun is
 * ever created for it -- waiting for one would leave the request stuck in SCHEDULED forever.
 */
class OperationControllerTest {

    @SuppressWarnings("unchecked")
    private final Context<GenerationRequest> contextMock = mock(Context.class);

    private GenerationRequest operationRequest(OperationConfig config) {
        return new GenerationRequestBuilder(GenerationRequestType.OPERATION).withId("CUSTOMID")
                .withStatus(SbomGenerationStatus.SCHEDULED)
                .withConfig(config)
                .build();
    }

    @Test
    void testScheduledWithDeliverableUrlsSkipsInitialization() throws Exception {
        OperationConfig config = OperationConfig.builder()
                .withOperationId("OP1")
                .withDeliverableUrls(List.of("https://example.com/deliverable.zip"))
                .build();

        GenerationRequest request = operationRequest(config);

        try (MockedStatic<SbomGenerationRequest> staticMock = Mockito.mockStatic(SbomGenerationRequest.class)) {
            staticMock.when(() -> SbomGenerationRequest.sync(Mockito.any())).thenReturn(new SbomGenerationRequest());

            UpdateControl<GenerationRequest> control = new OperationController().reconcile(request, contextMock);

            assertEquals(SbomGenerationStatus.INITIALIZED, request.getStatus());
            assertFalse(control.isNoUpdate());
        }
    }

    @Test
    void testScheduledWithoutDeliverableUrlsStillWaitsForInit() throws Exception {
        // No deliverable URLs: the init TaskRun fetches them from PNC, so the request must wait for it
        OperationConfig config = OperationConfig.builder().withOperationId("OP1").build();

        GenerationRequest request = operationRequest(config);

        try (MockedStatic<SbomGenerationRequest> staticMock = Mockito.mockStatic(SbomGenerationRequest.class)) {
            staticMock.when(() -> SbomGenerationRequest.sync(Mockito.any())).thenReturn(new SbomGenerationRequest());

            UpdateControl<GenerationRequest> control = new OperationController().reconcile(request, contextMock);

            // Still SCHEDULED, waiting for the init TaskRun (none exists in the secondary resources)
            assertEquals(SbomGenerationStatus.SCHEDULED, request.getStatus());
        }
    }
}

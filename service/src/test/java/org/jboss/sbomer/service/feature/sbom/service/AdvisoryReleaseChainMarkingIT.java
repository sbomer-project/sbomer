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
package org.jboss.sbomer.service.feature.sbom.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.jboss.pnc.build.finder.koji.KojiClientSession;
import org.jboss.sbomer.core.config.request.ErrataAdvisoryRequestConfig;
import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.core.features.sbom.enums.RequestEventType;
import org.jboss.sbomer.core.features.sbom.utils.ObjectMapperProvider;
import org.jboss.sbomer.core.test.TestResources;
import org.jboss.sbomer.service.feature.sbom.errata.ErrataClient;
import org.jboss.sbomer.service.feature.sbom.errata.dto.Errata;
import org.jboss.sbomer.service.feature.sbom.errata.dto.ErrataBuildList;
import org.jboss.sbomer.service.feature.sbom.model.RequestEvent;
import org.jboss.sbomer.service.feature.sbom.model.SbomGenerationRequest;
import org.jboss.sbomer.service.rest.otel.TracingRestClient;
import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.redhat.red.build.koji.model.xmlrpc.KojiBuildInfo;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectMock;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;

/**
 * The chaining intent is marked when build manifests are created for a SHIPPED_LIVE advisory (SBOMer-605, FR-2.2): the
 * request event gets {@code chain_release=pending}, so the {@code AdvisoryReleaseChainListener} can trigger the release
 * manifests once the builds finish.
 */
@QuarkusTest
@TestProfile(TestUmbProfile.class)
class AdvisoryReleaseChainMarkingIT {

    private static final String ADVISORY_ID = "139856";

    @Inject
    SbomGenerationRequestRepository requestRepository;

    @InjectMock
    @TracingRestClient
    ErrataClient errataClient;

    @InjectSpy
    AdvisoryService advisoryServiceUnderTest;

    @InjectSpy
    org.jboss.sbomer.service.feature.FeatureFlags featureFlags;

    @BeforeEach
    void setUp() throws IOException {
        Errata shippedLive = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_SHIPPED_LIVE.json"), Errata.class);
        Errata qe = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_QE.json"), Errata.class);
        ErrataBuildList buildList = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_QE_build_list.json"), ErrataBuildList.class);

        org.mockito.Mockito.lenient().when(errataClient.getErratum(ADVISORY_ID)).thenReturn(shippedLive);
        org.mockito.Mockito.lenient().when(errataClient.getErratum("139787")).thenReturn(qe);
        when(errataClient.getBuildsList(any())).thenReturn(buildList);

        // printAllErratumData() (debug logging in generateFromAdvisory) also fetches the release
        var release = ObjectMapperProvider.json()
                .readValue(
                        TestResources.asString("errata/api/release.json"),
                        org.jboss.sbomer.service.feature.sbom.errata.dto.ErrataRelease.class);
        org.mockito.Mockito.lenient().when(errataClient.getRelease(any())).thenReturn(release);
        var product = ObjectMapperProvider.json()
                .readValue(
                        TestResources.asString("errata/api/product.json"),
                        org.jboss.sbomer.service.feature.sbom.errata.dto.ErrataProduct.class);
        org.mockito.Mockito.lenient().when(errataClient.getProduct(any())).thenReturn(product);

        KojiClientSession session = org.mockito.Mockito.mock(KojiClientSession.class);
        try {
            when(session.getBuild(anyList())).thenReturn(List.of(createKojiBuildInfo()));
        } catch (com.redhat.red.build.koji.KojiClientException e) {
            throw new RuntimeException(e);
        }
        try {
            org.mockito.Mockito.doReturn(session).when(advisoryServiceUnderTest).getKojiSession();
        } catch (com.redhat.red.build.koji.KojiClientException e) {
            throw new RuntimeException(e);
        }
        org.mockito.Mockito.doNothing().when(advisoryServiceUnderTest).destroyKojiSession();

        when(featureFlags.errataIntegrationEnabled()).thenReturn(true);
        when(featureFlags.standardErrataImageManifestGenerationEnabled()).thenReturn(true);
    }

    private static KojiBuildInfo createKojiBuildInfo() {
        KojiBuildInfo kojiBuildInfo = new KojiBuildInfo();
        kojiBuildInfo.setName("podman-container");
        kojiBuildInfo.setVersion("9.4");
        kojiBuildInfo.setRelease("14.1728871566");
        kojiBuildInfo.setExtra(
                Map.of("image", Map.of("index", Map.of("pull", List.of("registry.com/rhel9-podman:9.4-14")))));
        return kojiBuildInfo;
    }

    private RequestEvent seedEvent(String advisoryId, boolean forceBuild) {
        return QuarkusTransaction.requiringNew().call(() -> {
            RequestEvent event = RequestEvent.createNew(
                    ErrataAdvisoryRequestConfig.builder().withAdvisoryId(advisoryId).withForceBuild(forceBuild).build(),
                    RequestEventType.REST,
                    Map.of("method", "POST", "address", "/api/v1beta1/generations"));
            return event.save();
        });
    }

    private RequestEvent reload(RequestEvent event) {
        return QuarkusTransaction.requiringNew()
                .call(() -> org.jboss.sbomer.service.feature.sbom.model.RequestEvent.findById(event.getId()));
    }

    @Test
    void testShippedLiveWithNoPriorBuildsMarksTheChain() {
        RequestEvent event = seedEvent(ADVISORY_ID, false);

        var generations = advisoryServiceUnderTest.generateFromAdvisory(event);

        // Build manifests are created...
        assertTrue(generations.size() >= 1, "Build manifests should be created");
        assertTrue(
                generations.stream().allMatch(g -> g.getType() == GenerationRequestType.CONTAINERIMAGE),
                "Docker advisory should produce container image generations");

        // ...and the chain intent is marked
        RequestEvent updated = reload(event);
        JsonNode updatedEvent = updated.getEvent();
        assertEquals(
                RequestEvent.CHAIN_RELEASE_PENDING,
                updatedEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        assertEquals(
                RequestEvent.CHAIN_RELEASE_REASON_NO_PRIOR_BUILDS,
                updatedEvent.path(RequestEvent.EVENT_KEY_CHAIN_RELEASE_REASON).asText());
    }

    @Test
    void testForceBuildMarksTheChainWithTheForceBuildReason() {
        RequestEvent event = seedEvent(ADVISORY_ID, true);

        advisoryServiceUnderTest.generateFromAdvisory(event);

        RequestEvent updated = reload(event);
        assertEquals(
                RequestEvent.CHAIN_RELEASE_PENDING,
                updated.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).asText());
        assertEquals(
                RequestEvent.CHAIN_RELEASE_REASON_FORCE_BUILD,
                updated.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_RELEASE_REASON).asText());
    }

    @Test
    void testQeDoesNotMarkTheChain() throws IOException {
        Errata qe = ObjectMapperProvider.json()
                .readValue(TestResources.asString("errata/api/erratum_QE.json"), Errata.class);
        when(errataClient.getErratum(ADVISORY_ID)).thenReturn(qe);

        RequestEvent event = seedEvent(ADVISORY_ID, false);

        advisoryServiceUnderTest.generateFromAdvisory(event);

        RequestEvent updated = reload(event);
        assertTrue(
                updated.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).isMissingNode()
                        || updated.getEvent().path(RequestEvent.EVENT_KEY_CHAIN_RELEASE).isNull(),
                "A QE advisory must not be marked for release chaining");
        assertNotNull(updated.getEventStatus());
    }

    @Test
    void testGeneratedBuildsAreLinkedToTheParentEvent() {
        RequestEvent event = seedEvent(ADVISORY_ID, false);

        var generations = advisoryServiceUnderTest.generateFromAdvisory(event);

        for (SbomGenerationRequest generation : generations) {
            SbomGenerationRequest stored = requestRepository.findById(generation.getId());
            assertNotNull(stored);
            // The generations are linked to the (now chain-marked) parent request event
            assertEquals(event.getId(), stored.getRequest().getId());
        }
    }
}

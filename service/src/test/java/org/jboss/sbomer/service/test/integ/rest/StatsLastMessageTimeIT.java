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
package org.jboss.sbomer.service.test.integ.rest;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.jboss.sbomer.core.features.sbom.utils.ObjectMapperProvider;
import org.jboss.sbomer.service.feature.sbom.model.RequestEvent;
import org.jboss.sbomer.service.feature.sbom.service.RequestEventRepository;
import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;

/**
 * The stats must show when the last UMB message arrived from PNC and from Errata (SBOMER-604, task 1.4, AC-014). The
 * values come from the database ({@code receival_time} of the last event per consumer), so they also work across
 * restarts and are reported even when UMB is disabled.
 */
@QuarkusTest
@TestProfile(TestUmbProfile.class)
class StatsLastMessageTimeIT {

    @Inject
    RequestEventRepository repository;

    private static ObjectNode event(String consumer) {
        ObjectNode event = ObjectMapperProvider.json().createObjectNode();
        event.put(RequestEvent.EVENT_KEY_UMB_CONSUMER, consumer);
        event.put(RequestEvent.EVENT_KEY_UMB_MSG, "{}");
        return event;
    }

    private RequestEvent insert(String consumer) {
        return QuarkusTransaction.requiringNew().call(() -> repository.createRequestEvent(null, event(consumer), null));
    }

    @Test
    void testConsumerLastMessageTimes() {
        Instant windowStart = Instant.now().minusSeconds(1);

        RequestEvent pncEvent = insert("PNC");
        RequestEvent errataEvent = insert("ERRATA");

        assertNotNull(pncEvent.getReceivalTime());
        assertNotNull(errataEvent.getReceivalTime());

        // The database column truncates sub-second precision, so compare within a window
        Instant windowEnd = Instant.now().plusSeconds(1);

        JsonNode stats = io.restassured.RestAssured.given()
                .when()
                .get("/api/v1beta1/stats")
                .then()
                .statusCode(200)
                .extract()
                .as(JsonNode.class);

        JsonNode pnc = stats.path("messaging").path("pncConsumer");
        JsonNode errata = stats.path("messaging").path("errataConsumer");

        assertTrue(pnc.has("lastMessageTime"), "The PNC consumer stats must contain lastMessageTime");
        assertTrue(errata.has("lastMessageTime"), "The Errata consumer stats must contain lastMessageTime");

        Instant pncLast = Instant.parse(pnc.get("lastMessageTime").asText());
        Instant errataLast = Instant.parse(errata.get("lastMessageTime").asText());

        // The seeded data is from 2024, so the just-inserted events must be the latest ones
        assertTrue(
                !pncLast.isBefore(windowStart) && !pncLast.isAfter(windowEnd),
                "PNC lastMessageTime should be the inserted event's receival time, was " + pncLast);
        assertTrue(
                !errataLast.isBefore(windowStart) && !errataLast.isAfter(windowEnd),
                "Errata lastMessageTime should be the inserted event's receival time, was " + errataLast);
    }
}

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
package org.jboss.sbomer.service.test.integ.feature.sbom.messaging;

import static io.restassured.RestAssured.given;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;
import org.jboss.sbomer.service.feature.sbom.features.umb.consumer.PncNotificationHandler;
import org.jboss.sbomer.service.test.utils.AmqpMessageHelper;
import org.jboss.sbomer.service.test.utils.umb.TestUmbRuntimeOffProfile;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import io.smallrye.reactive.messaging.memory.InMemoryConnector;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;

/**
 * UMB statically enabled but the runtime toggle off: no message must be consumed, no notification sent and the
 * {@code /notify} endpoint must return 503. Covers AC-004 (runtime part) and AC-005b (test plan scenarios K-12
 * runtime-off, K-15).
 */
@QuarkusTest
@TestProfile(TestUmbRuntimeOffProfile.class)
class UmbRuntimeToggleOffIT {

    @Inject
    @Connector("smallrye-in-memory")
    InMemoryConnector connector;

    @InjectSpy
    PncNotificationHandler handler;

    @Test
    void testNoRequestEventIsCreatedWhenRuntimeToggleIsOff() {

        JsonObject headers = new JsonObject(
                Map.of(
                        "type",
                        "BuildStateChange",
                        "timestamp",
                        1698076061381L,
                        "message-id",
                        "ID:runtime-off-test-1",
                        "destination",
                        "/topic/VirtualTopic.eng.pnc.builds"));

        // A message that would normally be processed (identified, new msg id) is delivered
        // while the runtime toggle is off
        connector.source("builds").send(AmqpMessageHelper.toMessage("{}", headers));

        // Give the consumer time to (wrongly) process it, then verify nothing happened
        Awaitility.await().during(3, TimeUnit.SECONDS).atMost(10, TimeUnit.SECONDS).until(() -> true);

        verifyNoInteractions(handler);
    }

    @Test
    void testNotifyEndpointReturns503WhenUmbIsInactive() {
        given().when()
                .post("/api/v1beta1/manifests/123456/notify")
                .then()
                .statusCode(503)
                .contentType(ContentType.JSON)
                .body("message", org.hamcrest.Matchers.equalTo("UMB notifications are disabled; nothing was sent"));
    }
}

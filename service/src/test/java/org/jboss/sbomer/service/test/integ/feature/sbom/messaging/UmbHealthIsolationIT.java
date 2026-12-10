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
import static org.hamcrest.Matchers.emptyOrNullString;

import org.jboss.sbomer.service.test.utils.umb.TestUmbProfile;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;

/**
 * The UMB channels' health must not contribute to liveness or readiness (SBOMER-604, FR-6.2, AC-015): an unreachable or
 * hanging broker must never fail the probes or restart the pod. The channel health is disabled through
 * {@code quarkus.messaging.health.<channel>.enabled=false} in {@code application.yaml}. The real proof with a dead
 * broker is the local k8s run (K-04/K-05); this test at least asserts the checks no longer report channel state.
 */
@QuarkusTest
@TestProfile(TestUmbProfile.class)
class UmbHealthIsolationIT {

    @Test
    void testLivenessDoesNotIncludeUmbChannelState() {
        given().when()
                .get("/q/health/live")
                .then()
                .statusCode(200)
                .body("status", org.hamcrest.Matchers.equalTo("UP"))
                // No UMB channel entries in the messaging liveness check data
                .body(
                        "checks.find { it.name.startsWith('SmallRye Reactive Messaging') }.data",
                        org.hamcrest.Matchers
                                .anyOf(emptyOrNullString(), org.hamcrest.Matchers.equalTo(java.util.Map.of())));
    }

    @Test
    void testReadinessDoesNotIncludeUmbChannelState() {
        given().when()
                .get("/q/health/ready")
                .then()
                // The overall readiness may be DOWN in the test profile because of the (pre-existing,
                // unrelated) Quarkus Operator SDK check, which only runs against a real cluster; the UMB
                // isolation is asserted on the messaging check itself
                .statusCode(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.is(200), org.hamcrest.Matchers.is(503)))
                .body(
                        "checks.find { it.name.startsWith('SmallRye Reactive Messaging') }.status",
                        org.hamcrest.Matchers.equalTo("UP"))
                .body(
                        "checks.find { it.name.startsWith('SmallRye Reactive Messaging') }.data",
                        org.hamcrest.Matchers
                                .anyOf(emptyOrNullString(), org.hamcrest.Matchers.equalTo(java.util.Map.of())));
    }
}

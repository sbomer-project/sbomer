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

import static io.restassured.RestAssured.given;

import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;

/**
 * The never-adopted v1beta2 ("SBOMer Next") API has been removed (SBOMER-606): every v1beta2 path must return 404, and
 * only v1beta1 (and the legacy v1alpha3, until it is removed too) may answer (AC-010).
 */
@QuarkusTest
class RemovedV1Beta2ApiIT {

    private void assertNotFound(String path) {
        given().when().get(path).then().statusCode(404);
    }

    @Test
    void testV1Beta2EndpointsAreGone() {
        assertNotFound("/api/v1beta2/generations");
        assertNotFound("/api/v1beta2/events");
        assertNotFound("/api/v1beta2/manifests");
        assertNotFound("/api/v1beta2/management/generators");
    }

    @Test
    void testV1Beta1StillWorks() {
        // Note: /stats is not usable in the plain test profile on this branch, because the global
        // UmbConfigProducer test mock turns the (PostgreSQL-syntax) messaging queries on against H2
        given().when().get("/api/v1beta1/generations").then().statusCode(200);
    }
}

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
 * The deprecated v1alpha3 API has been removed (SBOMER-606): every v1alpha3 path must return 404, and v1beta1 is the
 * only API left (AC-010).
 */
@QuarkusTest
class RemovedV1Alpha3ApiIT {

    @Test
    void testV1Alpha3EndpointsAreGone() {
        given().when().get("/api/v1alpha3/sboms").then().statusCode(404);
        given().when().get("/api/v1alpha3/sboms/requests").then().statusCode(404);
        given().when().get("/api/v1alpha3/stats").then().statusCode(404);
        given().when().get("/api/v1alpha3/sboms/purl/pkg:maven/foo@1.0").then().statusCode(404);
        given().when().post("/api/v1alpha3/sboms/generate/build/AABBCC").then().statusCode(404);
        given().when().post("/api/v1alpha3/generator/syft/image/image-name").then().statusCode(404);
        given().when().post("/api/v1alpha3/generator/advisory/12345").then().statusCode(404);
    }
}

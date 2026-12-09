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
 * The v1beta1 manifest lookup by purl (AC-016, D-009): {@code GET /api/v1beta1/manifests/{url-encoded purl}} returns
 * the same manifest the deprecated v1alpha3 {@code /sboms/purl/{purl}} endpoint returned, so removing v1alpha3 loses no
 * capability. The manifest is the one seeded by {@code import.sql} (id 416640206274228224).
 */
@QuarkusTest
class ManifestPurlLookupIT {

    static final String PURL = "pkg:maven/org.eclipse.microprofile.graphql/microprofile-graphql-parent@1.1.0.redhat-00008?type=pom";

    @Test
    void testManifestLookupById() {
        given().when()
                .get("/api/v1beta1/manifests/416640206274228224")
                .then()
                .statusCode(200)
                .body("id", org.hamcrest.Matchers.equalTo("416640206274228224"))
                .body("rootPurl", org.hamcrest.Matchers.equalTo(PURL));
    }

    @Test
    void testManifestLookupByPurl() {
        // A client URL-encodes the purl into the path segment: '/' as %2F, '?' as %3F
        String encoded = PURL.replace("/", "%2F").replace("?", "%3F").replace("=", "%3D");

        given().when()
                .get("/api/v1beta1/manifests/" + encoded)
                .then()
                .statusCode(200)
                .body("id", org.hamcrest.Matchers.equalTo("416640206274228224"))
                .body("rootPurl", org.hamcrest.Matchers.equalTo(PURL));
    }

    @Test
    void testManifestBomLookupByPurl() {
        given().when().pathParam("id", PURL).get("/api/v1beta1/manifests/{id}/bom").then().statusCode(200);
    }
}

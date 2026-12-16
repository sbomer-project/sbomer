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
package org.jboss.sbomer.test.e2e;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.awaitility.Awaitility;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public abstract class E2EBase {

    @Data
    public static class GenerationRequest {
        String id;
        String type;
    }

    public abstract String sbomerUriPropertyName();

    protected String getSbomerBaseUri() {
        return validateProperty(sbomerUriPropertyName());
    }

    private String validateProperty(String propertyName) {
        String uri = System.getProperty(propertyName);

        if (uri == null) {
            throw new RuntimeException(
                    String.format(
                            "Could not obtain required property, make sure you set the '-D%s' property",
                            propertyName));
        }

        return uri;
    }

    /*
     * This also means we will await completion of generations
     */
    protected void waitForRequest(String requestId, long time, TimeUnit unit) {
        Awaitility.await().atMost(time, unit).pollInterval(10, TimeUnit.SECONDS).until(() -> {
            final Response response = getRequest(requestId);
            final JsonPath jsonPath = response.body().jsonPath();

            final String type = jsonPath.getString("requestConfig.type");

            if (type == null) {
                // The request type hasn't got a manifest/generation attached yet, continue to poll
                log.info("Generation '{}': 'requestConfig.type' not available yet, continuing to poll...", requestId);
                return false;
            }

            final String status = jsonPath.getString("eventStatus");
            final String requestConfig = jsonPath.getString("requestConfig");

            log.info("Generation '{}' (requestConfig '{}') current status: {}", requestId, requestConfig, status);

            if ("[FAILED]".equals(status)) {
                log.error("Generation '{}' failed: {}", requestId, response.asPrettyString());
                throw new Exception(String.format("GenerationRequest '%s' failed, see logs above", requestId));
            }

            return "[SUCCESS]".equals(status);
        });

        log.info("Generation '{}' successfully finished", requestId);
    }

    protected void waitForRequest(String generationRequestId) {
        waitForRequest(generationRequestId, 30, TimeUnit.MINUTES);
    }

    protected void waitForGeneration(String generationRequestId) {
        waitForGeneration(generationRequestId, 30, TimeUnit.MINUTES);
    }

    protected void waitForGeneration(String generationId, long time, TimeUnit unit) {
        Awaitility.await().atMost(time, unit).pollInterval(10, TimeUnit.SECONDS).until(() -> {
            final Response response = getGeneration(generationId);

            final String status = response.body().jsonPath().getString("status");

            log.info(
                    "Generation '{}' (type: '{}', identifier: '{}') current status: {}",
                    generationId,
                    response.body().jsonPath().getString("type"),
                    response.body().jsonPath().getString("identifier"),
                    status);

            if (status.equals("FAILED")) {
                log.error("Generation '{}' failed: {}", generationId, response.asPrettyString());
                throw new Exception(String.format("GenerationRequest '%s' failed, see logs above", generationId));
            }

            return status.equals("FINISHED");
        });

        log.info("Generation '{}' successfully finished", generationId);
    }

    public Response getRequest(String requestId) {
        log.info("Fetching request with id '{}'", requestId);

        Response response = RestAssured.given()
                .baseUri(getSbomerBaseUri())
                .contentType(ContentType.JSON)
                .pathParam("id", requestId)
                .log()
                .all()
                .when()
                .get("/api/v1beta1/requests/id={id}");

        log.info("Got request: {}", response.body().asPrettyString());

        return response;
    }

    public Response getGeneration(String generationId) {
        log.info("Fetching generation with id '{}'", generationId);

        Response response = RestAssured.given()
                .baseUri(getSbomerBaseUri())
                .contentType(ContentType.JSON)
                .when()
                .get(String.format("/api/v1beta1/generations/%s", generationId));

        log.info("Got generation: {}", response.body().asPrettyString());

        return response;
    }

    public Response getManifestsForGeneration(String generationId) {
        log.info("Fetching manifests for generation with id '{}'", generationId);

        Response response = RestAssured.given()
                .baseUri(getSbomerBaseUri())
                .contentType(ContentType.JSON)
                .when()
                .get(String.format("/api/v1beta1/manifests?query=generation.id==%s", generationId));

        log.info("Got manifests for generation: {}", response.body().asPrettyString());

        return response;
    }

    /*
     * The manifests listing endpoint does not include the SBOM content, so in order to inspect it we need to fetch each
     * manifest individually.
     */
    public Response getManifest(String manifestId) {
        log.info("Fetching manifest with id '{}'", manifestId);

        Response response = RestAssured.given()
                .baseUri(getSbomerBaseUri())
                .contentType(ContentType.JSON)
                .when()
                .get(String.format("/api/v1beta1/manifests/%s", manifestId));

        log.info("Got manifest: {}", response.body().asPrettyString());

        return response;
    }

    public String requestGeneration(String jsonBody) {
        log.info("Requesting generation of manifest with jsonBody: {}", jsonBody);

        Response response = RestAssured.given()
                .baseUri(getSbomerBaseUri())
                .contentType(ContentType.JSON)
                .body(jsonBody)
                .when()
                .contentType(ContentType.JSON)
                .post("/api/v1beta1/generations");

        response.then().statusCode(202);

        log.info("Got request generation: {}", response.body().asPrettyString());

        return response.jsonPath().getString("id");
    }

    public List<String> generationIdsFromRequest(String requestID) {
        final Response response = getRequest(requestID);
        // Flatten and dedupe the generation IDs we get back
        List<String> ids = response.jsonPath().getList("manifests.generation.id.flatten()");
        return ids.stream().distinct().collect(Collectors.toList());
    }
}

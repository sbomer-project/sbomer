package org.jboss.sbomer.service.test.integ.feature.sbom.messaging;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.jboss.sbomer.service.feature.sbom.features.umb.AmqpUmbClientOptionProducer;
import org.jboss.sbomer.service.test.utils.umb.TestUmbDisabledProfile;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;

/**
 * UMB statically disabled, no UMB configuration at all: the application must start and never set up the AMQP client
 * options (no connection, no keystore read), and the stats must not contain a messaging section. Covers AC-003 /
 * AC-005a (test plan scenario K-03; the full health checks are covered by task 1.3 and the L3 run, since the Operator
 * SDK health check is down in the test profile for unrelated reasons).
 */
@QuarkusTest
@TestProfile(TestUmbDisabledProfile.class)
class UmbDisabledNoKeystoreIT {

    @Test
    void testApplicationStarts() {
        // The application answered REST calls, so it started cleanly with UMB disabled and no keystore environment
        given().when().get("/api/v1beta1/stats").then().statusCode(200);
    }

    @Test
    void testAmqpClientOptionsAreNeverSetUp() {
        // The flag is static, so record the state before and after exercising the application
        boolean invokedBefore = AmqpUmbClientOptionProducer.wasInvoked();

        given().when().get("/api/v1beta1/stats").then().statusCode(200);

        assertFalse(
                AmqpUmbClientOptionProducer.wasInvoked(),
                "AMQP client options must not be set up when UMB is disabled");
        assertEquals(invokedBefore, AmqpUmbClientOptionProducer.wasInvoked());
    }

    @Test
    void testStatsOmitMessagingWhenUmbIsDisabled() {
        String body = given().when().get("/api/v1beta1/stats").then().statusCode(200).extract().asString();

        assertFalse(
                body.contains("messaging"),
                "The stats response must not contain a 'messaging' section when UMB is disabled");
    }
}

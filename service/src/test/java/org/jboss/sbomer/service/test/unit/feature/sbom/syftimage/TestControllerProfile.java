package org.jboss.sbomer.service.test.unit.feature.sbom.syftimage;

import java.util.Map;
import java.util.Set;

import org.jboss.sbomer.service.test.utils.AlternativeRequestEventRepository;

import io.quarkus.test.junit.QuarkusTestProfile;

public class TestControllerProfile implements QuarkusTestProfile {
    @Override
    public Set<Class<?>> getEnabledAlternatives() {
        return Set.of(AlternativeRequestEventRepository.class);
    }

    // Override fault tolerance and logging
    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "Retry/maxRetries",
                "3",
                "Retry/delay",
                "250",
                "Retry/delayUnit",
                "millis",
                "ExponentialBackoff/maxDelay",
                "500",
                "Retry/maxDelayUnit",
                "millis",
                "Retry/maxDurationUnit",
                "millis",
                "Timeout/unit",
                "millis",
                "quarkus.log.console.enable",
                "false",
                "quarkus.log.file.enable",
                "false");
    }
}

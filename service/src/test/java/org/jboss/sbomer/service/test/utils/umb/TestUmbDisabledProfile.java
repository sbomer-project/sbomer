/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2023 Red Hat, Inc. and individual contributors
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
package org.jboss.sbomer.service.test.utils.umb;

import java.util.Map;
import java.util.Set;

import org.jboss.sbomer.service.test.utils.AlternativeRequestEventRepository;

import io.quarkus.test.junit.QuarkusTestProfile;

/**
 * A profile with the UMB integration statically disabled and no UMB-related test plumbing at all: the channels are not
 * switched to the in-memory connector (they are disabled) and no keystore environment is set. This mirrors a "UMB
 * disabled" deployment (test plan M0, K-03) and verifies that the application starts and never sets up AMQP client
 * options (AC-003 / AC-005a).
 */
public class TestUmbDisabledProfile implements QuarkusTestProfile {

    @Override
    public Set<Class<?>> getEnabledAlternatives() {
        // Only adapts the native JSON queries to the H2 test database; no UMB-related test plumbing
        return Set.of(AlternativeRequestEventRepository.class);
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of("sbomer.features.umb.enabled", "false");
    }
}

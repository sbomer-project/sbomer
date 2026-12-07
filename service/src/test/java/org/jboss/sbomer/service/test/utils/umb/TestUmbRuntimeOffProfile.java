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

import java.util.HashMap;
import java.util.Map;

/**
 * The {@link TestUmbProfile} with the {@code umb} runtime toggle turned off (config default
 * {@code SBOMER_FEATURE_UMB_ENABLED=false}). UMB is statically enabled, so the channels exist (switched to the
 * in-memory connector), but nothing must be consumed or produced. This verifies the runtime part of the single UMB
 * switch (AC-004, test plan K-12 runtime-off fallback).
 */
public class TestUmbRuntimeOffProfile extends TestUmbProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
        overrides.put("SBOMER_FEATURE_UMB_ENABLED", "false");
        return overrides;
    }
}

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
package org.jboss.sbomer.service.feature.sbom.features.analysis;

import java.time.Duration;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Configuration of the PNC deliverable analysis poller (SBOMER-604, FR-1.6).
 */
@ApplicationScoped
@ConfigMapping(prefix = "sbomer.service.analysis-poller")
public interface AnalysisPollerConfig {

    /**
     * Whether the poller is enabled.
     *
     * @return {@code true} when the poller runs
     */
    @WithDefault("true")
    boolean enabled();

    /**
     * How often pending analyses are polled in PNC.
     *
     * @return the polling interval
     */
    @WithDefault("30s")
    Duration interval();

    /**
     * How long an analysis may stay pending before it is failed as expired.
     *
     * @return the timeout
     */
    @WithDefault("4h")
    Duration timeout();

    /**
     * How many pending analyses are checked per poll cycle.
     *
     * @return the batch size
     */
    @WithDefault("50")
    @WithName("batch-size")
    int batchSize();
}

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
package org.jboss.sbomer.service.feature.sbom.config.features;

import java.time.Duration;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * @author Marek Goldmann
 */
@ApplicationScoped
@ConfigMapping(prefix = "sbomer.features.umb")
public interface UmbConfig {

    /**
     * Connection tuning for the UMB AMQP client. A missing, refusing or hanging broker must fail fast and never block
     * generations (SBOMER-604, NFR-002/NFR-003).
     */
    interface UmbConnectionConfig {
        /**
         * How long the AMQP client waits for the TCP connection to be established before giving up.
         *
         * @return the connect timeout
         */
        @WithDefault("5s")
        @WithName("connect-timeout")
        Duration connectTimeout();

        /**
         * How long the AMQP client waits between reconnect attempts.
         *
         * @return the reconnect interval
         */
        @WithDefault("5s")
        @WithName("reconnect-interval")
        Duration reconnectInterval();
    }

    interface UmbProducerConfig {
        /**
         * Enables the UMB producer feature
         *
         * @return {@code true} if enabled, {@code false} otherwise
         * @deprecated UMB usage is governed by the single {@code sbomer.features.umb.enabled} switch plus the
         *             {@code umb} runtime toggle (SBOMER-604). The producer runs whenever UMB is active; this setting
         *             is kept only for backwards compatibility with existing deployments and is no longer used as a
         *             gate.
         */
        @Deprecated(forRemoval = false)
        @WithDefault("false")
        @WithName("enabled")
        boolean isEnabled();
    }

    @WithDefault("false")
    @WithName("enabled")
    boolean isEnabled();

    UmbProducerConfig producer();

    /**
     * Connection tuning for the UMB AMQP client.
     *
     * @return the connection configuration
     */
    UmbConnectionConfig connection();
}

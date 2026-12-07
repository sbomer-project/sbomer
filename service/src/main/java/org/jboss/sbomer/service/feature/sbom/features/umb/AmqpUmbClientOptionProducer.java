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
package org.jboss.sbomer.service.feature.sbom.features.umb;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.sbomer.core.errors.ApplicationException;
import org.jboss.sbomer.service.feature.sbom.config.features.UmbConfig;

import io.smallrye.common.annotation.Identifier;
import io.vertx.amqp.AmqpClientOptions;
import io.vertx.core.net.PfxOptions;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * @author Marek Goldmann
 * @deprecated UMB is being decommissioned (SBOMER-503). This code is disabled rather than removed and is active only
 *             when {@code sbomer.features.umb.enabled} and the {@code umb} runtime toggle are on.
 */
@Deprecated(forRemoval = false)
@Singleton
@Slf4j
public class AmqpUmbClientOptionProducer {

    /**
     * Whether the {@link #getClientOptions()} producer method was ever invoked. Used by tests to verify that no AMQP
     * client options are set up when UMB is statically disabled (AC-005a).
     */
    private static final AtomicBoolean INVOKED = new AtomicBoolean(false);

    @Inject
    UmbConfig umbConfig;

    /**
     * Path to the PKCS12 keystore with the UMB client certificate. Set through the SBOMER_KEYSTORE_PATH environment
     * variable in deployments, or as a system property for local runs.
     */
    @Inject
    @ConfigProperty(name = "SBOMER_KEYSTORE_PATH")
    Optional<String> keystorePath;

    /**
     * Password of the PKCS12 keystore. Set through the SBOMER_KEYSTORE_PASSWORD environment variable in deployments, or
     * as a system property for local runs.
     */
    @Inject
    @ConfigProperty(name = "SBOMER_KEYSTORE_PASSWORD")
    Optional<String> keystorePassword;

    @Produces
    @Identifier("umb")
    public AmqpClientOptions getClientOptions() {
        INVOKED.set(true);
        log.info("Setting up AMQP client options");

        // Fail-safe: when UMB is statically disabled no channel should ever use these options. If we are invoked
        // anyway (e.g. a misconfigured channel), never read the keystore environment and return options that are
        // not used, instead of failing the application startup.
        if (!umbConfig.isEnabled()) {
            log.warn("Requested AMQP client options while UMB is statically disabled, returning unused defaults");
            return new AmqpClientOptions();
        }

        String path = keystorePath.orElse(System.getenv("SBOMER_KEYSTORE_PATH"));
        String password = keystorePassword.orElse(System.getenv("SBOMER_KEYSTORE_PASSWORD"));

        if (path == null || password == null) {
            throw new ApplicationException(
                    "The path or password to keystore was not provided, please make sure you set up the SBOMER_KEYSTORE_PATH and SBOMER_KEYSTORE_PASSWORD environment variables correctly");
        }

        if (Files.notExists(Path.of(path))) {
            throw new ApplicationException(
                    "The keystore file path provided by the SBOMER_KEYSTORE_PATH environment variable does not exist: '{}'",
                    path);
        }

        log.debug("Using '{}' keystore to read certificates to connect to AMQP broker", path);

        int connectTimeout = (int) umbConfig.connection().connectTimeout().toMillis();
        long reconnectInterval = umbConfig.connection().reconnectInterval().toMillis();

        log.debug(
                "Connecting to the UMB AMQP broker with a connect timeout of {}ms and a reconnect interval of {}ms",
                connectTimeout,
                reconnectInterval);

        return new AmqpClientOptions().setSsl(true)
                .setConnectTimeout(connectTimeout)
                .setReconnectInterval(reconnectInterval)
                .setPfxKeyCertOptions(new PfxOptions().setPath(path).setPassword(password));
    }

    /**
     * Whether the {@link #getClientOptions()} producer method was ever invoked. Test helper for AC-005a.
     *
     * @return {@code true} if the producer was invoked at least once
     */
    public static boolean wasInvoked() {
        return INVOKED.get();
    }
}

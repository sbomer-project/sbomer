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
package org.jboss.sbomer.service.feature.sbom.features.generator;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.jboss.sbomer.core.errors.ApplicationException;
import org.jboss.sbomer.service.feature.errors.FeatureDisabledException;
import org.jboss.sbomer.service.feature.sbom.atlas.AtlasHandler;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.NotificationService;
import org.jboss.sbomer.service.feature.sbom.features.umb.producer.UmbNotificationExecutor;
import org.jboss.sbomer.service.feature.sbom.k8s.reconciler.BuildController;
import org.jboss.sbomer.service.feature.sbom.model.Sbom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies that UMB notification problems never fail, delay or block a generation (SBOMER-604, task 1.2, D-023): the
 * notification is fire-and-forget on a bounded executor, and only the Atlas upload decides the post-generation outcome.
 */
class PerformPostTest {

    NotificationService notificationService;
    AtlasHandler atlasHandler;
    UmbNotificationExecutor executor;

    BuildController controller;

    @BeforeEach
    void setUp() {
        notificationService = mock(NotificationService.class);
        atlasHandler = mock(AtlasHandler.class);
        executor = new UmbNotificationExecutor();

        controller = new BuildController();
        controller.setNotificationService(notificationService);
        controller.setAtlasHandler(atlasHandler);
        controller.setUmbNotificationExecutor(executor);
    }

    private static List<Sbom> sboms() {
        Sbom sbom = new Sbom();
        sbom.setId("SBOM1");
        return List.of(sbom);
    }

    @Test
    void testUmbFailureDoesNotFailPostGeneration() {
        doThrow(new RuntimeException("UMB broker is unreachable")).when(notificationService).notifyCompleted(anyList());

        assertDoesNotThrow(() -> controller.performPost(sboms()));
    }

    @Test
    void testUmbDisabledIsExpectedAndQuiet() {
        doThrow(new FeatureDisabledException("UMB notifications are disabled")).when(notificationService)
                .notifyCompleted(anyList());

        assertDoesNotThrow(() -> controller.performPost(sboms()));
    }

    @Test
    void testHangingUmbSendDoesNotBlockPostGeneration() {
        CountDownLatch release = new CountDownLatch(1);

        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(notificationService).notifyCompleted(anyList());

        long start = System.nanoTime();
        controller.performPost(sboms());
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        // A hanging send must not block the reconcile loop; the notification continues in the background
        assertTrue(
                elapsedMillis < 1000,
                "performPost() must not wait for the UMB notification, took " + elapsedMillis + "ms");

        release.countDown();
    }

    @Test
    void testDroppedNotificationIsCounted() {
        CountDownLatch release = new CountDownLatch(1);

        // Occupy the worker and the queue first
        executor.execute(() -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                // Ignored
            }
        });
        for (int i = 0; i < UmbNotificationExecutor.QUEUE_CAPACITY; i++) {
            executor.execute(() -> {});
        }

        AtomicInteger dropped = new AtomicInteger(0);
        doAnswer(invocation -> {
            dropped.incrementAndGet();
            return null;
        }).when(notificationService).notifyCompleted(anyList());

        controller.performPost(sboms());

        // The task was dropped because the queue is full, the notification service is never called
        assertEqualsEventually(1, executor.getDroppedNotifications()::get);

        release.countDown();
    }

    @Test
    void testAtlasFailureStillFailsPostGeneration() {
        doThrow(new RuntimeException("Atlas is down")).when(atlasHandler).publishBuildManifests(anyList());

        // Atlas semantics are unchanged and out of scope: an Atlas failure still fails the post-generation step
        assertThrows(ApplicationException.class, () -> controller.performPost(sboms()));
    }

    private static void assertEqualsEventually(int expected, java.util.function.IntSupplier actual) {
        await().atMost(Duration.ofSeconds(5)).until(() -> actual.getAsInt() == expected);
    }
}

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
package org.jboss.sbomer.service.feature.sbom.features.umb.producer;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UmbNotificationExecutorTest {

    UmbNotificationExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new UmbNotificationExecutor();
    }

    @AfterEach
    void tearDown() {
        // Nothing to do: the daemon threads do not block the test JVM
    }

    private static Runnable throwingTask() {
        return () -> {
            throw new RuntimeException("boom");
        };
    }

    @Test
    void testExceptionsAreContained() {
        assertDoesNotThrow(() -> executor.execute(throwingTask()));

        await().atMost(Duration.ofSeconds(5)).until(() -> !executor.isBusy());
    }

    @Test
    void testExecuteNeverBlocks() {
        CountDownLatch release = new CountDownLatch(1);

        // Occupy the single worker thread and fill the whole queue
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

        // The queue is full now; execute must return immediately and count a drop
        long start = System.nanoTime();
        executor.execute(() -> {});
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(elapsedMillis < 1000, "execute() must never block, took " + elapsedMillis + "ms");
        assertEquals(1, executor.getDroppedNotifications().get());

        release.countDown();
    }

    @Test
    void testDroppedCounterCountsEveryDrop() {
        CountDownLatch release = new CountDownLatch(1);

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

        executor.execute(() -> {});
        executor.execute(() -> {});

        assertEquals(2, executor.getDroppedNotifications().get());

        release.countDown();
    }

    @Test
    @SuppressWarnings("unused")
    void testTaskActuallyRuns() {
        CountDownLatch ran = new CountDownLatch(1);

        executor.execute(ran::countDown);

        await().atMost(Duration.ofSeconds(5)).until(() -> ran.getCount() == 0);
    }

}

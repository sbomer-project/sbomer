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

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.quarkus.arc.Unremovable;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * A dedicated, bounded executor for UMB notification tasks. UMB sends are fire-and-forget (SBOMER-604, D-023): a
 * missing, refusing or hanging broker must never block, delay or fail a generation, so the notification runs on its own
 * single-threaded executor with a small bounded queue instead of the common pool, and tasks are never awaited by the
 * caller.
 *
 * <p>
 * If the queue is full (the broker is slow or down), the task is dropped and counted rather than blocking or throwing
 * into the reconciler.
 *
 * @deprecated UMB is being decommissioned (SBOMER-503). This code is disabled rather than removed and is active only
 *             when {@code sbomer.features.umb.enabled} and the {@code umb} runtime toggle are on.
 */
@Deprecated(forRemoval = false)
@ApplicationScoped
@Unremovable
@Slf4j
public class UmbNotificationExecutor {

    /**
     * Capacity of the notification queue. When full, notifications are dropped (counted and logged).
     */
    public static final int QUEUE_CAPACITY = 100;

    /**
     * Total number of notification tasks that were dropped because the queue was full.
     */
    @Getter
    private final AtomicInteger droppedNotifications = new AtomicInteger(0);

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            1,
            1,
            60L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            runnable -> {
                Thread thread = new Thread(runnable, "umb-notify");
                thread.setDaemon(true);
                return thread;
            },
            new RejectedExecutionHandler() {
                @Override
                public void rejectedExecution(Runnable runnable, ThreadPoolExecutor pool) {
                    int dropped = droppedNotifications.incrementAndGet();
                    log.warn(
                            "Dropped a UMB notification task: the queue is full (capacity {}, {} dropped in total). Is the UMB broker unreachable?",
                            QUEUE_CAPACITY,
                            dropped);
                }
            });

    /**
     * Runs the given task asynchronously, never throwing back to the caller and never blocking it. If the queue is full
     * the task is dropped and counted.
     *
     * @param task the notification task to run
     */
    public void execute(Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    // Never let a failing task kill the worker thread or leak into the caller
                    log.warn("A UMB notification task failed: {}", e.getMessage(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            // The custom rejection handler already counted and logged the drop
            log.debug("UMB notification task rejected: {}", e.getMessage());
        }
    }

    /**
     * Whether a notification task is currently being executed.
     *
     * @return {@code true} if the executor is busy
     */
    public boolean isBusy() {
        return executor.getActiveCount() > 0;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}

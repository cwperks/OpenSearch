/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.tasks;

import org.opensearch.common.Nullable;
import org.opensearch.common.annotation.InternalApi;
import org.opensearch.common.lease.Releasable;
import org.opensearch.common.lease.Releasables;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns cleanup for one registered task. A listener or response write can throw and trigger
 * a second terminal callback. Only cleanup is guarded so both callbacks can still be forwarded.
 * The dispatching thread restores its own context independently of asynchronous completion.
 *
 * @opensearch.internal
 */
@InternalApi
public final class TaskCompletion {
    private final TaskManager manager;
    private final AtomicReference<Task> pending;
    private final Releasable beforeUnregister;
    private final Releasable afterUnregister;

    private TaskCompletion(TaskManager manager, Task task, @Nullable Releasable beforeUnregister, @Nullable Releasable afterUnregister) {
        this.manager = manager;
        this.pending = new AtomicReference<>(task);
        this.beforeUnregister = beforeUnregister;
        this.afterUnregister = afterUnregister;
    }

    /** Release the parent's child-node registration before unregistering the local task. */
    public static TaskCompletion forLocalTask(TaskManager manager, Task task, Releasable unregisterChildNode) {
        return new TaskCompletion(manager, task, unregisterChildNode, null);
    }

    /** Keep tracking a cancellable channel task until it has been unregistered. */
    public static TaskCompletion forInboundTask(TaskManager manager, Task task, @Nullable Releasable stopTracking) {
        return new TaskCompletion(manager, task, null, stopTracking);
    }

    /** Complete without reporting an outcome, as on the inbound transport path. */
    public void completeWithoutOutcome() {
        complete(null);
    }

    /** Claim cleanup before calling out to listeners, which may themselves trigger completion. */
    public void complete(@Nullable TaskOutcome outcome) {
        Task task = pending.getAndSet(null);
        if (task == null) {
            return;
        }
        if (beforeUnregister == null && afterUnregister == null) {
            unregister(task, outcome);
        } else {
            Releasables.close(beforeUnregister, () -> unregister(task, outcome), afterUnregister);
        }
    }

    private void unregister(Task task, @Nullable TaskOutcome outcome) {
        if (outcome == null) {
            manager.unregister(task);
        } else {
            manager.unregister(task, outcome);
        }
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.tasks;

import org.opensearch.common.lease.Releasable;
import org.opensearch.test.OpenSearchTestCase;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

public class TaskCompletionTests extends OpenSearchTestCase {
    private final TaskManager manager = mock(TaskManager.class);
    private final Task task = mock(Task.class);

    public void testLocalCleanupClaimsTaskBeforeCallingListeners() {
        Releasable unregisterChild = mock(Releasable.class);
        TaskCompletion completion = TaskCompletion.forLocalTask(manager, task, unregisterChild);
        doAnswer(invocation -> {
            completion.complete(TaskOutcome.failure(new IllegalStateException("reentrant")));
            return null;
        }).when(unregisterChild).close();

        completion.complete(TaskOutcome.SUCCESS);

        var order = inOrder(unregisterChild, manager);
        order.verify(unregisterChild).close();
        order.verify(manager).unregister(task, TaskOutcome.SUCCESS);
        verifyNoMoreInteractions(unregisterChild, manager);
    }

    public void testInboundCleanupStopsTrackingAfterUnregister() {
        Releasable stopTracking = mock(Releasable.class);
        TaskCompletion completion = TaskCompletion.forInboundTask(manager, task, stopTracking);
        completion.completeWithoutOutcome();
        completion.completeWithoutOutcome();

        var order = inOrder(manager, stopTracking);
        order.verify(manager).unregister(task);
        order.verify(stopTracking).close();
        verifyNoMoreInteractions(manager, stopTracking);
    }

    public void testChildCleanupFailureStillUnregistersTask() {
        RuntimeException failure = new IllegalStateException("child cleanup");
        TaskCompletion completion = TaskCompletion.forLocalTask(manager, task, () -> { throw failure; });
        assertSame(failure, expectThrows(IllegalStateException.class, () -> completion.complete(TaskOutcome.SUCCESS)));
        completion.complete(TaskOutcome.failure(failure));
        verify(manager).unregister(task, TaskOutcome.SUCCESS);
        verifyNoMoreInteractions(manager);
    }

    public void testConcurrentCompletionCleansUpOnce() throws Exception {
        Releasable stopTracking = mock(Releasable.class);
        TaskCompletion completion = TaskCompletion.forInboundTask(manager, task, stopTracking);
        CyclicBarrier start = new CyclicBarrier(2);
        FutureTask<Void> response = new FutureTask<>(() -> {
            start.await();
            completion.completeWithoutOutcome();
            return null;
        });
        Thread worker = new Thread(response);
        worker.start();
        start.await();
        completion.completeWithoutOutcome();
        response.get();
        worker.join();
        verify(manager).unregister(task);
        verify(stopTracking).close();
    }
}

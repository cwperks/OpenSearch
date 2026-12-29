/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.transport;

import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.support.ChannelActionListener;
import org.opensearch.common.settings.Settings;
import org.opensearch.core.transport.TransportResponse;
import org.opensearch.tasks.Task;
import org.opensearch.tasks.TaskManager;
import org.opensearch.tasks.TaskOutcome;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.TestThreadPool;
import org.opensearch.threadpool.ThreadPool;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class RequestHandlerRegistryTests extends OpenSearchTestCase {

    private ThreadPool threadPool;
    private TaskManager taskManager;
    private final AtomicInteger completed = new AtomicInteger();

    @Override
    public void setUp() throws Exception {
        super.setUp();
        threadPool = new TestThreadPool(getTestName());
        taskManager = new TaskManager(Settings.EMPTY, threadPool, Collections.emptySet());
        taskManager.addTaskEventListeners(new TaskManager.TaskEventListeners() {
            @Override
            public void onTaskCompleted(Task task, TaskOutcome outcome) {
                completed.incrementAndGet();
            }
        });
    }

    @Override
    public void tearDown() throws Exception {
        terminate(threadPool);
        super.tearDown();
    }

    private RequestHandlerRegistry<TransportRequest> registry(TransportRequestHandler<TransportRequest> handler) {
        return new RequestHandlerRegistry<>("internal:test", in -> null, taskManager, handler, ThreadPool.Names.SAME, false, false);
    }

    private TransportChannel channel() {
        TransportChannel channel = mock(TransportChannel.class);
        when(channel.getChannelType()).thenReturn("test");
        return channel;
    }

    public void testTaskUnregisteredOnceWhenSendingResponseFails() throws Exception {
        TransportChannel channel = channel();
        doThrow(new IOException("send failed")).when(channel).sendResponse(any(TransportResponse.class));
        TransportRequest request = new TransportRequest() {
        };

        registry(
            (req, taskChannel, task) -> new ChannelActionListener<TransportResponse, TransportRequest>(taskChannel, "internal:test", req)
                .onResponse(TransportResponse.Empty.INSTANCE)
        ).processMessageReceived(request, channel);

        assertEquals(1, completed.get());
        assertTrue(taskManager.getTasks().isEmpty());
    }

    public void testTaskUnregisteredOnceWhenHandlerThrowsAfterResponding() {
        TransportRequest request = new TransportRequest() {
        };

        expectThrows(IllegalStateException.class, () -> registry((req, taskChannel, task) -> {
            taskChannel.sendResponse(TransportResponse.Empty.INSTANCE);
            throw new IllegalStateException("handler failed");
        }).processMessageReceived(request, channel()));

        assertEquals(1, completed.get());
        assertTrue(taskManager.getTasks().isEmpty());
    }

    public void testStreamingTaskRemainsRegisteredUntilCompletion() throws Exception {
        var stream = new AtomicReference<TransportChannel>();
        registry((request, channel, task) -> stream.set(channel)).processMessageReceived(new TransportRequest() {
        }, channel());

        stream.get().sendResponseBatch(TransportResponse.Empty.INSTANCE);
        stream.get().sendResponseBatch(TransportResponse.Empty.INSTANCE, true);
        assertEquals(0, completed.get());
        assertEquals(1, taskManager.getTasks().size());

        stream.get().completeStream();
        assertEquals(1, completed.get());
        assertTrue(taskManager.getTasks().isEmpty());
    }

    public void testFailureBeforeHandoffUnregistersTask() {
        IOException failure = new IOException("handler failed");
        var registry = registry((request, channel, task) -> { throw failure; });
        assertSame(failure, expectThrows(IOException.class, () -> registry.processMessageReceived(new TransportRequest() {
        }, channel())));
        assertEquals(1, completed.get());
        assertTrue(taskManager.getTasks().isEmpty());
    }

    public void testChannelSetupFailureUnregistersTask() {
        var channel = mock(BaseTcpTransportChannel.class);
        when(channel.getChannelType()).thenReturn("test");
        var failure = new IllegalStateException("channel unavailable");
        when(channel.getChannel()).thenThrow(failure);
        // SearchRequest creates a cancellable task, so registration must obtain the TCP channel.
        SearchRequest request = new SearchRequest();
        var registry = registry((req, ch, task) -> fail("handler should not be called"));
        assertSame(failure, expectThrows(IllegalStateException.class, () -> registry.processMessageReceived(request, channel)));
        assertEquals(1, completed.get());
        assertTrue(taskManager.getTasks().isEmpty());
    }
}

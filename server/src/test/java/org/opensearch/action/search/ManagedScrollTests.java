/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.action.search;

import org.opensearch.OpenSearchSecurityException;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionType;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.core.tasks.TaskId;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.TestThreadPool;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.node.NodeClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ManagedScrollTests extends OpenSearchTestCase {
    private final ThreadPool pool = new TestThreadPool(getClass().getName());
    private final SearchTask parent = new SearchTask(1, "transport", "test", () -> "scan", TaskId.EMPTY_TASK_ID, Map.of());
    private final SearchRequest request = new SearchRequest("docs").scroll(TimeValue.timeValueMinutes(1));
    private final PlainActionFuture<Void> done = PlainActionFuture.newFuture();
    private final List<String> cleared = new ArrayList<>();

    @Override
    public void tearDown() throws Exception {
        try {
            ThreadPool.terminate(pool, 10, TimeUnit.SECONDS);
        } finally {
            super.tearDown();
        }
    }

    public void testAsyncDecisionRestoresCallerAndClearsLatestIdOnce() {
        ThreadContext context = pool.getThreadContext();
        context.putHeader("caller", "alice");
        PlainActionFuture<ActionListener<ManagedScroll.Decision>> held = PlainActionFuture.newFuture();
        ManagedScroll.scan(new RecordingClient(), parent, request, (hits, next) -> held.onResponse(next), done);
        assertFalse(done.isDone());
        try (ThreadContext.StoredContext ignored = context.stashContext()) {
            context.putHeader("caller", "worker");
            held.actionGet().onResponse(ManagedScroll.Decision.CONTINUE);
            held.actionGet().onResponse(ManagedScroll.Decision.STOP);
            assertEquals("worker", context.getHeader("caller"));
        }
        done.actionGet(5, TimeUnit.SECONDS);
        assertEquals(List.of("last"), cleared);
        assertNull(request.allowPartialSearchResults());
        assertFalse(request.getParentTask().isSet());
    }

    public void testConsumerFailureSurvivesCleanupFailure() {
        pool.getThreadContext().putHeader("caller", "alice");
        RecordingClient client = new RecordingClient();
        client.failCleanup = true;
        IllegalStateException failure = new IllegalStateException("consumer");
        ManagedScroll.scan(client, parent, request, (hits, next) -> { throw failure; }, done);
        assertSame(failure, expectThrows(IllegalStateException.class, () -> done.actionGet(5, TimeUnit.SECONDS)));
        assertEquals("cleanup", failure.getSuppressed()[0].getMessage());
        assertEquals(List.of("first"), cleared);
    }

    public void testDeniedContinuationFailsScanAndAttemptsCleanup() {
        pool.getThreadContext().putHeader("caller", "alice");
        RecordingClient client = new RecordingClient();
        client.denial = new OpenSearchSecurityException("scroll denied");
        ManagedScroll.scan(client, parent, request, (hits, next) -> next.onResponse(ManagedScroll.Decision.CONTINUE), done);
        assertSame(client.denial, expectThrows(OpenSearchSecurityException.class, () -> done.actionGet(5, TimeUnit.SECONDS)));
        assertEquals(List.of("first"), cleared);
    }

    public void testTimeoutClosesWithoutDeliveringPartialPage() {
        pool.getThreadContext().putHeader("caller", "alice");
        RecordingClient client = new RecordingClient();
        client.timeout = true;
        ManagedScroll.scan(client, parent, request, (hits, next) -> fail("partial page"), done);
        expectThrows(IllegalStateException.class, () -> done.actionGet(5, TimeUnit.SECONDS));
        assertEquals(List.of("first"), cleared);
    }

    public void testOnlyBoundLocalOperationsCanBeClaimedOnce() {
        pool.getThreadContext().putHeader("caller", "alice");
        RecordingClient client = new RecordingClient();
        client.checkOperations = true;
        ManagedScroll.scan(client, parent, request, (hits, next) -> next.onResponse(ManagedScroll.Decision.CONTINUE), done);
        done.actionGet(5, TimeUnit.SECONDS);
        assertEquals(2, client.claims);
        assertFalse(ManagedScroll.claimOperation(new SearchScrollRequest("first"), SearchScrollAction.NAME, client, client.subject));
        ClearScrollRequest clear = new ClearScrollRequest();
        clear.addScrollId("last");
        assertFalse(ManagedScroll.claimOperation(clear, ClearScrollAction.NAME, client, client.subject));
    }

    private class RecordingClient extends NodeClient {
        private final Object subject = new Object();
        private boolean checkOperations;
        private int claims;

        private void verifyOperation(ActionRequest request, String action) {
            assertFalse(ManagedScroll.claimOperation(request, SearchAction.NAME, this, subject));
            assertFalse(ManagedScroll.claimOperation(request, action, this, new Object()));
            assertFalse(ManagedScroll.claimOperation(request, action, new RecordingClient(), subject));
            assertTrue(ManagedScroll.claimOperation(request, action, this, subject));
            assertFalse(ManagedScroll.claimOperation(request, action, this, subject));
            claims++;
        }

        private OpenSearchSecurityException denial;
        private boolean failCleanup;
        private boolean timeout;

        RecordingClient() {
            super(Settings.EMPTY, pool);
        }

        @Override
        public String getLocalNodeId() {
            return "local";
        }

        @Override
        @SuppressWarnings("unchecked")
        public <Request extends ActionRequest, Response extends ActionResponse> void doExecute(
            ActionType<Response> action,
            Request request,
            ActionListener<Response> listener
        ) {
            assertEquals("alice", pool.getThreadContext().getHeader("caller"));
            if (request instanceof ClearScrollRequest clear) {
                if (checkOperations) {
                    verifyOperation(clear, action.name());
                    expectThrows(UnsupportedOperationException.class, () -> clear.setScrollIds(List.of("different")));
                    expectThrows(UnsupportedOperationException.class, () -> clear.addScrollId("different"));
                    expectThrows(UnsupportedOperationException.class, () -> clear.fromXContent(null));
                }
                assertFalse(clear.getParentTask().isSet());
                cleared.addAll(clear.getScrollIds());
                if (failCleanup) {
                    throw new IllegalStateException("cleanup");
                }
                listener.onResponse((Response) new ClearScrollResponse(true, 1));
                return;
            }
            assertEquals(new TaskId("local", parent.getId()), request.getParentTask());
            SearchResponse page = mock(SearchResponse.class);
            if (request instanceof SearchRequest initial) {
                if (checkOperations) {
                    ManagedScroll.bindSubject(initial, subject);
                    ManagedScroll.bindSubject(initial, new Object());
                }
                assertEquals(Boolean.FALSE, initial.allowPartialSearchResults());
                when(page.getScrollId()).thenReturn("first");
                when(page.isTimedOut()).thenReturn(timeout);
                when(page.getHits()).thenReturn(new SearchHits(new SearchHit[] { new SearchHit(1) }, null, 1f));
            } else {
                if (checkOperations) {
                    verifyOperation(request, action.name());
                    expectThrows(UnsupportedOperationException.class, () -> ((SearchScrollRequest) request).scrollId("different"));
                }
                assertEquals("first", ((SearchScrollRequest) request).scrollId());
                if (denial != null) {
                    listener.onFailure(denial);
                    return;
                }
                when(page.getScrollId()).thenReturn("last");
                when(page.getHits()).thenReturn(SearchHits.empty());
            }
            listener.onResponse((Response) page);
        }
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.action.search;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.support.ContextPreservingActionListener;
import org.opensearch.common.annotation.InternalApi;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.tasks.TaskCancelledException;
import org.opensearch.core.tasks.TaskId;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.search.Scroll;
import org.opensearch.search.SearchHits;
import org.opensearch.tasks.CancellableTask;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.ParentTaskAssigningClient;
import org.opensearch.transport.client.node.NodeClient;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Consumes one scroll page at a time under the initiating thread context.
 * The initial search requires normal authorization. An authorization plugin can bind its caller
 * to the scan and recognize the subsequent local operations without exposing the cursor.
 *
 * @opensearch.internal
 */
@InternalApi
public final class ManagedScroll {
    /** Whether to request another page or end the scan early. */
    public enum Decision {
        CONTINUE,
        STOP
    }

    private final ParentTaskAssigningClient client;
    private final Session session;
    private final CancellableTask parent;
    private final Scroll scroll;
    private final Supplier<ThreadContext.StoredContext> context;
    private final BiConsumer<SearchHits, ActionListener<Decision>> consumer;
    private final ActionListener<Void> completion;
    // Each callback hands control to exactly one successor. Only one page can be outstanding.
    private String scrollId;

    private ManagedScroll(
        NodeClient client,
        CancellableTask parent,
        Scroll scroll,
        BiConsumer<SearchHits, ActionListener<Decision>> consumer,
        ActionListener<Void> completion
    ) {
        this.client = new ParentTaskAssigningClient(client, new TaskId(client.getLocalNodeId(), parent.getId()));
        this.session = new Session(client);
        this.parent = parent;
        this.scroll = scroll;
        this.context = client.threadPool().getThreadContext().newRestorableContext(false);
        this.consumer = Objects.requireNonNull(consumer);
        this.completion = ActionListener.notifyOnce(completion);
    }

    /**
     * Starts a scan using the request's scroll keep-alive. The consumer must complete its listener
     * once per nonempty page, synchronously or asynchronously. Cancellation is checked between pages.
     * Completion runs after cleanup and reports the original failure if cleanup also failed.
     */
    public static void scan(
        NodeClient client,
        CancellableTask parent,
        SearchRequest request,
        BiConsumer<SearchHits, ActionListener<Decision>> consumer,
        ActionListener<Void> completion
    ) {
        if (request.scroll() == null) {
            throw new IllegalArgumentException("A managed scroll requires a scroll keep-alive");
        }
        ManagedScroll scan = new ManagedScroll(client, parent, request.scroll(), consumer, completion);
        SearchRequest initial = new InitialSearch(request, scan.session).allowPartialSearchResults(false);
        scan.fetch(listener -> scan.client.search(initial, listener));
    }

    /**
     * Associates the authorized initial search with a node-local subject. The subject is compared
     * by identity and never serialized. Regular searches are unaffected.
     */
    public static void bindSubject(SearchRequest request, Object subject) {
        if (request instanceof InitialSearch initial) {
            initial.session.subject.compareAndSet(null, Objects.requireNonNull(subject));
        }
    }

    /**
     * Claims one continuation or release for the original local client and subject. Only this
     * scan can create these requests. Transport deserialization creates ordinary requests instead.
     */
    public static boolean claimOperation(ActionRequest request, String action, Client client, Object subject) {
        if (request instanceof NextPage next && SearchScrollAction.NAME.equals(action)) {
            return next.operation.claim(client, subject);
        }
        if (request instanceof Release release && ClearScrollAction.NAME.equals(action)) {
            return release.operation.claim(client, subject);
        }
        return false;
    }

    private record Session(NodeClient client, AtomicReference<Object> subject) {
        Session(NodeClient client) {
            this(client, new AtomicReference<>());
        }
    }

    private static final class InitialSearch extends SearchRequest {
        private final Session session;

        InitialSearch(SearchRequest request, Session session) {
            super(request);
            this.session = session;
        }
    }

    private static final class Operation {
        private final AtomicReference<Session> session;

        Operation(Session session) {
            this.session = new AtomicReference<>(session);
        }

        boolean claim(Client client, Object subject) {
            Session current = session.get();
            return current != null
                && current.client == client
                && subject != null
                && current.subject.get() == subject
                && session.compareAndSet(current, null);
        }
    }

    private static final class NextPage extends SearchScrollRequest {
        private final Operation operation;

        NextPage(Session session, String id, Scroll keepAlive) {
            super(id);
            super.scroll(keepAlive);
            operation = new Operation(session);
        }

        @Override
        public SearchScrollRequest scrollId(String id) {
            throw new UnsupportedOperationException("Managed scroll IDs are immutable");
        }

        @Override
        public SearchScrollRequest scroll(Scroll keepAlive) {
            throw new UnsupportedOperationException("Managed scroll keep-alive is immutable");
        }
    }

    private static final class Release extends ClearScrollRequest {
        private final Operation operation;

        Release(Session session, String id) {
            super.setScrollIds(List.of(id));
            operation = new Operation(session);
        }

        @Override
        public void fromXContent(XContentParser parser) {
            throw new UnsupportedOperationException("Managed scroll IDs are immutable");
        }

        @Override
        public void setScrollIds(List<String> ids) {
            throw new UnsupportedOperationException("Managed scroll IDs are immutable");
        }

        @Override
        public void scrollIds(List<String> ids) {
            throw new UnsupportedOperationException("Managed scroll IDs are immutable");
        }
    }

    private void fetch(Consumer<ActionListener<SearchResponse>> dispatch) {
        if (parent.isCancelled()) {
            finish(new TaskCancelledException(parent.getReasonCancelled()));
            return;
        }
        execute(dispatch, ActionListener.wrap(this::onPage, this::finish));
    }

    private void onPage(SearchResponse response) {
        if ("_all".equals(response.getScrollId())) {
            finish(new IllegalStateException("Invalid managed scroll ID"));
            return;
        }
        if (response.getScrollId() != null) {
            scrollId = response.getScrollId();
        }
        if (parent.isCancelled()) {
            finish(new TaskCancelledException(parent.getReasonCancelled()));
        } else if (response.isTimedOut() || response.getFailedShards() > 0 || Boolean.TRUE.equals(response.isTerminatedEarly())) {
            finish(new IllegalStateException("Incomplete search results during managed scroll"));
        } else if (response.getHits().getHits().length == 0) {
            finish(null);
        } else if (response.getScrollId() == null) {
            finish(new IllegalStateException("Missing scroll ID for nonempty page"));
        } else {
            execute(next -> consumer.accept(response.getHits(), next), ActionListener.wrap(this::onDecision, this::finish));
        }
    }

    private void onDecision(Decision decision) {
        switch (decision) {
            case STOP -> finish(null);
            case CONTINUE -> fetch(listener -> client.searchScroll(new NextPage(session, scrollId, scroll), listener));
        }
    }

    private void finish(Exception failure) {
        if (scrollId == null) {
            complete(failure, null);
            return;
        }
        ClearScrollRequest clear = new Release(session, scrollId);
        // Cleanup must still run when the parent task has been cancelled.
        execute(
            (ActionListener<ClearScrollResponse> listener) -> client.unwrap().clearScroll(clear, listener),
            ActionListener.wrap(
                response -> complete(failure, response.isSucceeded() ? null : new IllegalStateException("Failed to clear managed scroll")),
                cleanupFailure -> complete(failure, cleanupFailure)
            )
        );
    }

    private void complete(Exception failure, Exception cleanupFailure) {
        if (failure != null) {
            if (cleanupFailure != null && failure != cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            completion.onFailure(failure);
        } else if (cleanupFailure != null) {
            completion.onFailure(cleanupFailure);
        } else {
            completion.onResponse(null);
        }
    }

    private <T> void execute(Consumer<ActionListener<T>> operation, ActionListener<T> listener) {
        ActionListener<T> callback = ActionListener.notifyOnce(new ContextPreservingActionListener<>(context, listener));
        try {
            operation.accept(callback);
        } catch (Exception e) {
            callback.onFailure(e);
        }
    }
}

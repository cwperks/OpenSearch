/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.search;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionType;
import org.opensearch.action.OriginalIndices;
import org.opensearch.action.admin.indices.settings.get.GetSettingsRequest;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchShardTask;
import org.opensearch.action.support.ActionFilter;
import org.opensearch.action.support.ContextPreservingActionListener;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.QueryRewriteContext;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.indices.IndicesService;
import org.opensearch.indices.TermsLookup;
import org.opensearch.plugins.ActionPlugin;
import org.opensearch.plugins.Plugin;
import org.opensearch.plugins.SearchPlugin;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.internal.AliasFilter;
import org.opensearch.search.internal.ShardSearchRequest;
import org.opensearch.test.OpenSearchSingleNodeTestCase;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.FilterClient;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import static org.opensearch.test.hamcrest.OpenSearchAssertions.assertAcked;
import static org.opensearch.test.hamcrest.OpenSearchAssertions.assertHitCount;

public class SearchRewriteClientTests extends OpenSearchSingleNodeTestCase {
    private static final String LOOKUP_INDEX = "lookup-data";
    private static final String TARGET_INDEX = "target-data";
    private static final String CHILD_SCOPE = "test-rewrite-child";

    @Override
    protected Collection<Class<? extends Plugin>> getPlugins() {
        return pluginList(RewriteClientPlugin.class);
    }

    public void testCoordinatorRewriteScopesEachLookupDispatch() {
        prepareLookupData();
        assertAcked(client().admin().indices().prepareCreate(TARGET_INDEX));
        client().prepareIndex(TARGET_INDEX).setId("1").setSource("color", "blue").get();
        client().admin().indices().prepareRefresh(TARGET_INDEX).get();

        TermsLookup lookup = new TermsLookup(LOOKUP_INDEX, null, "color", QueryBuilders.matchAllQuery());
        assertHitCount(client().prepareSearch(TARGET_INDEX).setQuery(QueryBuilders.termsLookupQuery("color", lookup)).get(), 1);
    }

    public void testShardAliasRewriteUsesScopedClient() {
        prepareLookupData();
        assertAcked(client().admin().indices().prepareCreate(TARGET_INDEX));
        client().prepareIndex(TARGET_INDEX).setId("1").setSource("color", "blue").get();
        client().admin().indices().prepareRefresh(TARGET_INDEX).get();

        TermsLookup lookup = new TermsLookup(LOOKUP_INDEX, "1", "color");
        SearchService searchService = getInstanceFromNode(SearchService.class);
        var shard = getInstanceFromNode(IndicesService.class).indexServiceSafe(resolveIndex(TARGET_INDEX)).getShard(0);
        // Exercise the shard handoff directly: alias creation validates filters synchronously.
        ShardSearchRequest request = new ShardSearchRequest(
            OriginalIndices.NONE,
            new SearchRequest(TARGET_INDEX).allowPartialSearchResults(true).source(new SearchSourceBuilder()),
            shard.shardId(),
            1,
            new AliasFilter(QueryBuilders.termsLookupQuery("color", lookup), "target-alias"),
            1.0f,
            -1,
            null,
            null
        );
        PlainActionFuture<SearchPhaseResult> future = new PlainActionFuture<>();
        searchService.executeQueryPhase(request, false, new SearchShardTask(123L, "", "", "", null, Map.of()), future);
        SearchPhaseResult result = future.actionGet();
        try {
            assertNotNull(result.queryResult().topDocs());
            assertNull(((TermsQueryBuilder) request.getAliasFilter().getQueryBuilder()).termsLookup());
        } finally {
            searchService.freeReaderContext(result.getContextId());
        }
    }

    public void testFailedLookupRestoresCallerContext() {
        QueryRewriteContext context = getInstanceFromNode(IndicesService.class).getRewriteContext(() -> 0L);
        ThreadContext threadContext = client().threadPool().getThreadContext();
        PlainActionFuture<String> completion = new PlainActionFuture<>();
        context.registerAsyncAction(
            (client, listener) -> client.get(new GetRequest(LOOKUP_INDEX, "fail"), ActionListener.map(listener, response -> null))
        );
        try (ThreadContext.StoredContext ignored = threadContext.newStoredContext(false)) {
            threadContext.putHeader("test-rewrite-caller", "parent");
            context.executeAsyncActions(ActionListener.wrap(unused -> fail("expected lookup failure"), failure -> {
                assertNull(threadContext.getTransient(CHILD_SCOPE));
                assertEquals("parent", threadContext.getHeader("test-rewrite-caller"));
                completion.onResponse(failure.getMessage());
            }));
            assertEquals("synthetic lookup failure", completion.actionGet(10, TimeUnit.SECONDS));
        }
    }

    private void prepareLookupData() {
        assertAcked(client().admin().indices().prepareCreate(LOOKUP_INDEX));
        client().prepareIndex(LOOKUP_INDEX).setId("1").setSource("color", "blue").get();
        client().admin().indices().prepareRefresh(LOOKUP_INDEX).get();
    }

    public static class RewriteClientPlugin extends Plugin implements SearchPlugin, ActionPlugin {
        private ThreadContext threadContext;
        private Executor executor;

        @Override
        public Optional<UnaryOperator<Client>> getSearchRewriteClientWrapper() {
            return Optional.of(client -> {
                threadContext = client.threadPool().getThreadContext();
                executor = client.threadPool().generic();
                return new FilterClient(client) {
                    @Override
                    protected <Request extends ActionRequest, Response extends ActionResponse> void doExecute(
                        ActionType<Response> action,
                        Request request,
                        ActionListener<Response> listener
                    ) {
                        assertNull("child scope must not leak into the next dispatch", threadContext.getTransient(CHILD_SCOPE));
                        ActionListener<Response> parentListener = ContextPreservingActionListener.wrapPreservingContext(
                            listener,
                            threadContext
                        );
                        try (ThreadContext.StoredContext ignored = threadContext.newStoredContext(false)) {
                            threadContext.putTransient(CHILD_SCOPE, true);
                            super.doExecute(action, request, parentListener);
                        }
                    }
                };
            });
        }

        @Override
        public List<ActionFilter> getActionFilters() {
            return List.of(new ActionFilter.Simple() {
                @Override
                public int order() {
                    return 0;
                }

                @Override
                protected boolean apply(String action, ActionRequest request, ActionListener<?> listener) {
                    if (request instanceof GetRequest get && LOOKUP_INDEX.equals(get.index())) {
                        assertEquals(Boolean.TRUE, threadContext.getTransient(CHILD_SCOPE));
                        if ("fail".equals(get.id())) {
                            executor.execute(() -> listener.onFailure(new IllegalArgumentException("synthetic lookup failure")));
                            return false;
                        }
                    } else if (request instanceof GetSettingsRequest settings && List.of(settings.indices()).contains(LOOKUP_INDEX)) {
                        assertEquals(Boolean.TRUE, threadContext.getTransient(CHILD_SCOPE));
                    } else if (request instanceof SearchRequest search && List.of(search.indices()).contains(LOOKUP_INDEX)) {
                        assertEquals(Boolean.TRUE, threadContext.getTransient(CHILD_SCOPE));
                    } else if (request instanceof SearchRequest search && List.of(search.indices()).contains(TARGET_INDEX)) {
                        assertNull(threadContext.getTransient(CHILD_SCOPE));
                    }
                    return true;
                }
            });
        }
    }
}

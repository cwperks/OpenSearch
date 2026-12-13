/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.action.search;

import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.tasks.TaskCancelledException;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.tasks.CancellableTask;
import org.opensearch.tasks.TaskManager;
import org.opensearch.test.OpenSearchIntegTestCase;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.node.NodeClient;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.SUITE, numDataNodes = 2)
public class ManagedScrollIT extends OpenSearchIntegTestCase {
    public void testScanAcrossShards() throws Exception {
        createIndex("docs", Settings.builder().put("index.number_of_shards", 2).put("index.number_of_replicas", 0).build());
        ensureGreen("docs");
        for (int i = 0; i < 7; i++) {
            client().prepareIndex("docs").setId(Integer.toString(i)).setSource("value", i).get();
        }
        refresh("docs");
        Set<String> seen = new HashSet<>();
        AtomicInteger pages = new AtomicInteger();
        PlainActionFuture<Void> done = PlainActionFuture.newFuture();
        scan((hits, next) -> {
            pages.incrementAndGet();
            for (SearchHit hit : hits) {
                assertTrue(seen.add(hit.getId()));
            }
            next.onResponse(ManagedScroll.Decision.CONTINUE);
        }, done);
        done.actionGet(30, TimeUnit.SECONDS);
        assertEquals(4, pages.get());
        assertEquals(7, seen.size());
        assertClosed();
    }

    public void testStopOrCancelWhilePageIsHeld() throws Exception {
        createIndex("docs");
        client().prepareIndex("docs").setSource("value", 1).get();
        refresh("docs");
        for (boolean cancel : new boolean[] { false, true }) {
            PlainActionFuture<Void> done = PlainActionFuture.newFuture();
            PlainActionFuture<ActionListener<ManagedScroll.Decision>> held = PlainActionFuture.newFuture();
            CancellableTask parent = scan((hits, next) -> held.onResponse(next), done);
            ActionListener<ManagedScroll.Decision> next = held.actionGet(30, TimeUnit.SECONDS);
            assertFalse(done.isDone());
            if (cancel) {
                parent.cancel("cancelled during page processing");
                next.onResponse(ManagedScroll.Decision.CONTINUE);
                expectThrows(TaskCancelledException.class, () -> done.actionGet(30, TimeUnit.SECONDS));
            } else {
                next.onResponse(ManagedScroll.Decision.STOP);
                done.actionGet(30, TimeUnit.SECONDS);
            }
            assertClosed();
        }
    }

    private CancellableTask scan(BiConsumer<SearchHits, ActionListener<ManagedScroll.Decision>> consumer, ActionListener<Void> completion) {
        String node = internalCluster().getDataNodeNames().iterator().next();
        NodeClient client = internalCluster().getInstance(NodeClient.class, node);
        TaskManager tasks = internalCluster().getInstance(TransportService.class, node).getTaskManager();
        SearchRequest request = new SearchRequest("docs").source(new SearchSourceBuilder().size(2)).scroll(TimeValue.timeValueMinutes(1));
        CancellableTask parent = (CancellableTask) tasks.register("transport", SearchAction.NAME, request);
        ManagedScroll.scan(client, parent, request, consumer, ActionListener.runBefore(completion, () -> tasks.unregister(parent)));
        return parent;
    }

    private void assertClosed() throws Exception {
        assertBusy(() -> assertEquals(0L, client().admin().indices().prepareStats("docs").get().getTotal().getSearch().getOpenContexts()));
    }
}

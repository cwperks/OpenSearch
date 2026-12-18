/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.index.fielddata.plain;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FilterDirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.BytesRef;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.core.common.breaker.CircuitBreaker;
import org.opensearch.core.common.breaker.CircuitBreakingException;
import org.opensearch.index.fielddata.IndexFieldDataCache;
import org.opensearch.indices.breaker.HierarchyCircuitBreakerService;
import org.opensearch.search.aggregations.support.CoreValuesSourceType;
import org.opensearch.test.OpenSearchTestCase;

import java.io.IOException;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class ReaderLocalOrdinalsDirectoryReaderTests extends OpenSearchTestCase {
    private static final FilterDirectoryReader.SubReaderWrapper IDENTITY = new FilterDirectoryReader.SubReaderWrapper() {
        @Override
        public LeafReader wrap(LeafReader reader) {
            return reader;
        }
    };

    private static class LocalReader extends ReaderLocalOrdinalsDirectoryReader {
        LocalReader(DirectoryReader reader) throws IOException {
            super(nonClosing(reader), IDENTITY);
        }

        @Override
        protected DirectoryReader doWrapDirectoryReader(DirectoryReader reader) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CacheHelper getReaderCacheHelper() {
            return in.getReaderCacheHelper();
        }
    }

    // As in IndexShard, each view owns a wrapper but the engine owns the physical reader.
    private static DirectoryReader nonClosing(DirectoryReader reader) throws IOException {
        return new FilterDirectoryReader(reader, IDENTITY) {
            @Override
            protected void doClose() {}

            @Override
            public CacheHelper getReaderCacheHelper() {
                return in.getReaderCacheHelper();
            }

            @Override
            protected DirectoryReader doWrapDirectoryReader(DirectoryReader delegate) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static DirectoryReader index(Directory directory) throws IOException {
        try (IndexWriter writer = new IndexWriter(directory, newIndexWriterConfig().setMergePolicy(NoMergePolicy.INSTANCE))) {
            for (String term : List.of("blue", "green")) {
                Document document = new Document();
                document.add(new SortedSetDocValuesField("tags", new BytesRef(term)));
                writer.addDocument(document);
                writer.commit();
            }
        }
        return DirectoryReader.open(directory);
    }

    private static HierarchyCircuitBreakerService breakers(String limit) {
        return new HierarchyCircuitBreakerService(
            Settings.builder()
                .put(HierarchyCircuitBreakerService.USE_REAL_MEMORY_USAGE_SETTING.getKey(), false)
                .put(HierarchyCircuitBreakerService.FIELDDATA_CIRCUIT_BREAKER_LIMIT_SETTING.getKey(), limit)
                .build(),
            List.of(),
            new ClusterSettings(Settings.EMPTY, ClusterSettings.BUILT_IN_CLUSTER_SETTINGS)
        );
    }

    public void testReaderLifetimeAndIsolation() throws Exception {
        var service = breakers("10mb");
        var breaker = service.getBreaker(CircuitBreaker.FIELDDATA);
        var cache = mock(IndexFieldDataCache.class);
        var field = new SortedSetOrdinalsIndexFieldData.Builder("tags", CoreValuesSourceType.BYTES).build(cache, service);
        try (Directory dir = newDirectory(); DirectoryReader reader = index(dir)) {
            try (var first = new LocalReader(reader)) {
                var a = field.loadGlobal(first);
                long bytes = breaker.getUsed();
                assertTrue(bytes > 0);
                var again = field.loadGlobal(first);
                assertNotSame(a, again);
                assertSame(a.getOrdinalMap(), again.getOrdinalMap());
                assertEquals(bytes, breaker.getUsed());
                try (var second = new LocalReader(reader)) {
                    assertSame(first.getReaderCacheHelper(), second.getReaderCacheHelper());
                    assertNotSame(a.getOrdinalMap(), field.loadGlobal(second).getOrdinalMap());
                    assertEquals(2 * bytes, breaker.getUsed());
                }
                assertEquals(bytes, breaker.getUsed());
            }
            assertEquals(0L, breaker.getUsed());
            verifyNoInteractions(cache);
            field.loadGlobal(reader);
            verify(cache).load(reader, field);
        }
    }

    public void testOuterWrapperAndFailedLoad() throws Exception {
        var cache = mock(IndexFieldDataCache.class);
        var service = breakers("1b");
        var breaker = service.getBreaker(CircuitBreaker.FIELDDATA);
        var field = new SortedSetOrdinalsIndexFieldData.Builder("tags", CoreValuesSourceType.BYTES).build(cache, service);
        try (
            Directory dir = newDirectory();
            DirectoryReader reader = index(dir);
            DirectoryReader outer = new FilterDirectoryReader(new LocalReader(reader), IDENTITY) {
                @Override
                public CacheHelper getReaderCacheHelper() {
                    return in.getReaderCacheHelper();
                }

                @Override
                protected DirectoryReader doWrapDirectoryReader(DirectoryReader delegate) {
                    throw new UnsupportedOperationException();
                }
            }
        ) {
            expectThrows(CircuitBreakingException.class, () -> field.loadGlobal(outer));
            expectThrows(CircuitBreakingException.class, () -> field.loadGlobal(outer));
            assertEquals(2L, breaker.getTrippedCount());
            verifyNoInteractions(cache);
        }
        assertEquals(0L, breaker.getUsed());
    }
}

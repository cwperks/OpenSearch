/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.search.aggregations.bucket.terms;

import org.apache.lucene.document.Field;
import org.apache.lucene.document.SortedNumericDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FilterDirectoryReader;
import org.apache.lucene.index.FilterLeafReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.FixedBitSet;
import org.opensearch.index.mapper.KeywordFieldMapper;
import org.opensearch.index.mapper.NumberFieldMapper;
import org.opensearch.search.aggregations.AggregationBuilder;
import org.opensearch.search.aggregations.AggregatorTestCase;
import org.opensearch.search.aggregations.support.MultiTermsValuesSourceConfig;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class LiveDocsBucketScopeTests extends AggregatorTestCase {
    // Two documents per segment. Only the first is in scope.
    private static class View extends FilterDirectoryReader implements LiveDocsBucketScope {
        private int requests;

        View(DirectoryReader reader) throws IOException {
            super(reader, new SubReaderWrapper() {
                @Override
                public LeafReader wrap(LeafReader leaf) {
                    FixedBitSet live = new FixedBitSet(leaf.maxDoc());
                    live.set(0);
                    return new FilterLeafReader(leaf) {
                        @Override
                        public Bits getLiveDocs() {
                            return live;
                        }

                        @Override
                        public int numDocs() {
                            return 1;
                        }

                        @Override
                        public CacheHelper getCoreCacheHelper() {
                            return in.getCoreCacheHelper();
                        }

                        @Override
                        public CacheHelper getReaderCacheHelper() {
                            return null;
                        }
                    };
                }
            });
        }

        @Override
        public Bits bucketDocs(LeafReaderContext leaf) {
            requests++;
            return leaf.reader().getLiveDocs();
        }

        @Override
        public CacheHelper getReaderCacheHelper() {
            return in.getReaderCacheHelper();
        }

        @Override
        protected DirectoryReader doWrapDirectoryReader(DirectoryReader reader) throws IOException {
            return new View(reader);
        }
    }

    private static void add(IndexWriter writer, String tag, int n) throws IOException {
        writer.addDocument(
            List.of(
                new StringField("select", tag, Field.Store.NO),
                new SortedSetDocValuesField("tag", new BytesRef(tag)),
                new SortedSetDocValuesField("category", new BytesRef("x")),
                new SortedNumericDocValuesField("number", n)
            )
        );
    }

    public void testMissingScopeDoesNotFallBackToAllDocs() throws IOException {
        try (Directory dir = newDirectory()) {
            try (IndexWriter writer = new IndexWriter(dir, newIndexWriterConfig())) {
                add(writer, "red", 10);
                add(writer, "blue", 20);
            }
            try (View reader = new View(DirectoryReader.open(dir)) {
                @Override
                public Bits bucketDocs(LeafReaderContext leaf) {
                    return null;
                }
            }) {
                assertTrue(LiveDocsBucketScope.applies(reader));
                expectThrows(NullPointerException.class, () -> LiveDocsBucketScope.candidates(reader, reader.leaves().get(0)));
            }
        }
    }

    public void testKeywords() throws IOException {
        for (String hint : List.of("global_ordinals", "map")) {
            check(new TermsAggregationBuilder("test").field("tag").executionHint(hint).minDocCount(0), Map.of("red", 1L, "blue", 0L));
        }
    }

    public void testNumeric() throws IOException {
        check(new TermsAggregationBuilder("test").field("number").minDocCount(0), Map.of("10", 1L, "20", 0L));
    }

    public void testMixed() throws IOException {
        check(pair("number"), Map.of("red|10", 1L, "blue|20", 0L));
    }

    public void testOrdinalPairs() throws IOException {
        check(pair("category"), Map.of("red|x", 1L, "blue|x", 0L));
    }

    private static MultiTermsAggregationBuilder pair(String field) {
        return new MultiTermsAggregationBuilder("test").terms(
            List.of(
                new MultiTermsValuesSourceConfig.Builder().setFieldName("tag").build(),
                new MultiTermsValuesSourceConfig.Builder().setFieldName(field).build()
            )
        ).minDocCount(0);
    }

    public void testNoMatches() throws IOException {
        check(new TermsAggregationBuilder("test").field("tag").minDocCount(0), Map.of("red", 0L, "blue", 0L), "absent", true);
    }

    public void testUnmarkedReaderKeepsDeletedTerms() throws IOException {
        check(
            new TermsAggregationBuilder("test").field("tag").minDocCount(0),
            Map.of("red", 1L, "blue", 0L, "amber", 0L, "green", 0L),
            "red",
            false
        );
    }

    public void testDefaultMinimum() throws IOException {
        check(new TermsAggregationBuilder("test").field("tag"), Map.of("red", 1L));
    }

    private void check(AggregationBuilder builder, Map<String, Long> expected) throws IOException {
        check(builder, expected, "red", true);
    }

    private void check(AggregationBuilder builder, Map<String, Long> expected, String selected, boolean scoped) throws IOException {
        try (Directory dir = newDirectory()) {
            try (IndexWriter writer = new IndexWriter(dir, newIndexWriterConfig().setMergePolicy(NoMergePolicy.INSTANCE))) {
                add(writer, "red", 10);
                add(writer, "amber", 30);
                writer.commit();
                add(writer, "blue", 20);
                add(writer, "green", 40);
                if (scoped == false) {
                    writer.commit();
                    writer.deleteDocuments(new Term("select", "amber"), new Term("select", "green"));
                }
            }
            try (DirectoryReader reader = scoped ? new View(DirectoryReader.open(dir)) : DirectoryReader.open(dir)) {
                assertEquals(2, reader.leaves().size());
                InternalTerms<?, ?> result = searchAndReduce(
                    new IndexSearcher(reader),
                    new TermQuery(new Term("select", selected)),
                    builder,
                    false,
                    new KeywordFieldMapper.KeywordFieldType("tag"),
                    new KeywordFieldMapper.KeywordFieldType("category"),
                    new NumberFieldMapper.NumberFieldType("number", NumberFieldMapper.NumberType.LONG)
                );
                Map<String, Long> counts = new HashMap<>();
                result.getBuckets().forEach(bucket -> counts.put(bucket.getKeyAsString(), bucket.getDocCount()));
                assertEquals(expected, counts);
                if (reader instanceof View view) {
                    assertEquals(expected.containsValue(0L) ? reader.leaves().size() : 0, view.requests);
                }
            }
        }
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.search.aggregations.bucket.terms;

import org.apache.lucene.index.FilterDirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.util.Bits;
import org.opensearch.common.annotation.ExperimentalApi;

import java.io.IOException;
import java.util.Objects;

/**
 * Supplies the documents eligible to contribute keys to zero-count terms buckets.
 * A query can match a subset of that population. This does not filter query results.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public interface LiveDocsBucketScope {
    /**
     * Called only when a collector needs to enumerate empty buckets. Return a non-null bitset
     * covering the leaf, excluding deleted documents. Multiple collectors may request the same leaf.
     */
    Bits bucketDocs(LeafReaderContext leaf) throws IOException;

    /** Preserve ordinary enumeration, including deleted terms, unless a reader opts in. */
    static Bits candidates(IndexReader reader, LeafReaderContext leaf) throws IOException {
        LiveDocsBucketScope scope = find(reader);
        if (scope == null) {
            return null;
        }
        Bits docs = Objects.requireNonNull(scope.bucketDocs(leaf), "Missing bucket scope");
        if (docs.length() != leaf.reader().maxDoc()) {
            throw new IllegalStateException("Bucket scope does not match leaf size");
        }
        return docs;
    }

    /** Whether the reader scopes zero-count terms. Checking this never evaluates the scope. */
    static boolean applies(IndexReader reader) {
        return find(reader) != null;
    }

    private static LiveDocsBucketScope find(IndexReader reader) {
        while (reader instanceof FilterDirectoryReader wrapper) {
            if (wrapper instanceof LiveDocsBucketScope scope) {
                return scope;
            }
            reader = wrapper.getDelegate();
        }
        return null;
    }
}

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

/**
 * Opt in when the reader's live documents define the population for zero-count terms buckets.
 * A query can match a subset of that population. This does not filter query results.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public interface LiveDocsBucketScope {
    /** Preserve ordinary enumeration, including deleted terms, unless a reader opts in. */
    static Bits candidates(IndexReader reader, LeafReaderContext leaf) {
        return applies(reader) ? leaf.reader().getLiveDocs() : null;
    }

    /** Whether zero-count terms should be discovered from live documents. */
    static boolean applies(IndexReader reader) {
        while (reader instanceof FilterDirectoryReader wrapper) {
            if (wrapper instanceof LiveDocsBucketScope) {
                return true;
            }
            reader = wrapper.getDelegate();
        }
        return false;
    }
}

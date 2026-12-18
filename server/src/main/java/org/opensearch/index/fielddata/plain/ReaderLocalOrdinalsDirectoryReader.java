/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.index.fielddata.plain;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FilterDirectoryReader;
import org.opensearch.common.annotation.ExperimentalApi;
import org.opensearch.core.common.breaker.CircuitBreaker;
import org.opensearch.index.fielddata.IndexOrdinalsFieldData;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * A reader whose sorted-set doc values expose a different dictionary from the delegate.
 * Global ordinals for that view belong to this wrapper, even though the directory reader
 * cache helper must still identify the underlying index. Does not change other caches.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public abstract class ReaderLocalOrdinalsDirectoryReader extends FilterDirectoryReader {
    // Outer wrappers (for example cancellation-aware readers) can have different leaf views.
    private record Key(DirectoryReader view, SortedSetOrdinalsIndexFieldData field) {
    }

    private final Map<Key, IndexOrdinalsFieldData> ordinals = new HashMap<>();

    /** Wrap the leaves that supply the reader-specific dictionary. */
    protected ReaderLocalOrdinalsDirectoryReader(DirectoryReader delegate, SubReaderWrapper wrapper) throws IOException {
        super(delegate, wrapper);
    }

    static ReaderLocalOrdinalsDirectoryReader find(DirectoryReader reader) {
        while (reader instanceof FilterDirectoryReader filter) {
            if (filter instanceof ReaderLocalOrdinalsDirectoryReader local) {
                return local;
            }
            reader = filter.getDelegate();
        }
        return null;
    }

    IndexOrdinalsFieldData load(DirectoryReader view, SortedSetOrdinalsIndexFieldData field) throws Exception {
        synchronized (ordinals) {
            ensureOpen();
            Key key = new Key(view, field);
            IndexOrdinalsFieldData data = ordinals.get(key);
            if (data == null) {
                data = field.loadGlobalDirect(view);
                ordinals.put(key, data);
            }
            return data;
        }
    }

    @Override
    protected void doClose() throws IOException {
        try {
            // The builder charges the ordinal map to the fielddata breaker. These maps
            // never enter the node cache, so no eviction listener will release them.
            synchronized (ordinals) {
                ordinals.forEach((key, data) -> {
                    long bytes = data.getOrdinalMap().ramBytesUsed();
                    key.field().breakerService.getBreaker(CircuitBreaker.FIELDDATA).addWithoutBreaking(-bytes);
                });
                ordinals.clear();
            }
        } finally {
            super.doClose();
        }
    }
}

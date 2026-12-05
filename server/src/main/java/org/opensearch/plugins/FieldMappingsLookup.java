/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.plugins;

import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.common.annotation.ExperimentalApi;
import org.opensearch.search.indexaware.IndexMappingSourceCache;

/**
 * Node-provided lookup of parsed field mappings. Plugins can obtain it from the {@link PluginComponentRegistry}
 * during component creation and pass the {@link IndexMetadata} from the cluster state they are using.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public final class FieldMappingsLookup {
    private final IndexMappingSourceCache cache;

    /** Creates a lookup backed by the node's field mapping cache. */
    public FieldMappingsLookup(IndexMappingSourceCache cache) {
        this.cache = cache;
    }

    /**
     * Returns an immutable view of the mapping's {@code properties} section, backed by the same parsed
     * mappings used by index-aware search. Plugins resolving user-provided field references must also
     * apply the node's {@link FieldFilterProvider}.
     *
     * @param indexMetadata the concrete index metadata from the caller's cluster state snapshot
     * @return the field mappings for the supplied index
     */
    public IndexMappings forIndex(IndexMetadata indexMetadata) {
        var fields = cache.getFieldMappings(indexMetadata);
        return fields.isEmpty() ? IndexMappings.EMPTY : new IndexMappings(fields);
    }
}

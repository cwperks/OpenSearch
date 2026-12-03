/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.plugins;

import org.apache.lucene.util.RamUsageEstimator;
import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.cluster.metadata.MappingMetadata;
import org.opensearch.common.annotation.ExperimentalApi;
import org.opensearch.common.cache.Cache;
import org.opensearch.common.cache.CacheBuilder;
import org.opensearch.common.compress.CompressedXContent;
import org.opensearch.common.settings.Setting;
import org.opensearch.common.settings.Settings;
import org.opensearch.core.common.unit.ByteSizeValue;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * Node-provided lookup of parsed field mappings. Plugins can obtain it from the {@link PluginComponentRegistry}
 * during component creation and pass the {@link IndexMetadata} from the cluster state they are using.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public final class FieldMappingsLookup {
    /** Estimated heap budget for the local node's field mapping cache. Zero disables caching. */
    public static final Setting<ByteSizeValue> CACHE_SIZE = Setting.memorySizeSetting(
        "indices.mapping.field_mappings_cache.size",
        "1%",
        Setting.Property.NodeScope
    ).withDescription("Estimated heap budget for cached field mappings on this node. Set to 0 to disable caching.");

    private static final long MAP_BYTES = RamUsageEstimator.shallowSizeOfInstance(LinkedHashMap.class) + RamUsageEstimator
        .shallowSizeOfInstance(Collections.unmodifiableMap(Map.of()).getClass());
    // Each entry holds a hash and pointers to its key, value, and neighboring entries.
    private static final long MAP_ENTRY_BYTES = RamUsageEstimator.alignObjectSize(
        RamUsageEstimator.NUM_BYTES_OBJECT_HEADER + Integer.BYTES + 5L * RamUsageEstimator.NUM_BYTES_OBJECT_REF
    );
    private static final long LIST_BYTES = RamUsageEstimator.shallowSizeOfInstance(ArrayList.class) + RamUsageEstimator
        .shallowSizeOfInstance(Collections.unmodifiableList(new ArrayList<>()).getClass());
    private static final long ENTRY_BYTES = RamUsageEstimator.shallowSizeOfInstance(CacheKey.class) + RamUsageEstimator
        .shallowSizeOfInstance(ParsedFields.class) + RamUsageEstimator.shallowSizeOfInstance(MappingMetadata.class) + RamUsageEstimator
            .shallowSizeOfInstance(CompressedXContent.class);

    private static final long INDEX_MAPPINGS_BYTES = RamUsageEstimator.shallowSizeOfInstance(IndexMappings.class);

    private final Cache<CacheKey, ParsedFields> cache;

    /** Creates the node's lookup with the configured cache budget. */
    public FieldMappingsLookup(Settings settings) {
        long maxBytes = CACHE_SIZE.get(settings).getBytes();
        cache = CacheBuilder.<CacheKey, ParsedFields>builder().setMaximumWeight(maxBytes).weigher((key, value) -> value.bytes()).build();
    }

    /**
     * Returns an immutable view of the mapping's {@code properties} section.
     * Embedded binary values use the same Base64 representation as JSON. The result contains raw index
     * metadata and has no request-specific field visibility filtering. Plugins resolving user-provided
     * field references must also apply the node's {@link FieldFilterProvider}.
     *
     * @param indexMetadata the concrete index metadata from the caller's cluster state snapshot
     * @return the field mappings for the supplied index
     */
    public IndexMappings forIndex(IndexMetadata indexMetadata) {
        MappingMetadata mapping = indexMetadata.mapping();
        if (mapping == null) {
            return IndexMappings.EMPTY;
        }
        try {
            return cache.computeIfAbsent(new CacheKey(mapping), key -> parse(key.mapping())).mappings();
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed to parse field mappings for " + indexMetadata.getIndex(), e.getCause());
        }
    }

    private static ParsedFields parse(MappingMetadata mapping) {
        Object properties = mapping.sourceAsMap().get("properties");
        // The key can keep the compressed mapping alive after its cluster state is released.
        long[] bytes = { ENTRY_BYTES + RamUsageEstimator.sizeOf(mapping.type()) + RamUsageEstimator.sizeOf(mapping.source().compressed()) };
        if (properties instanceof Map<?, ?> map) {
            return new ParsedFields(new IndexMappings(freezeMap(map, bytes)), bytes[0] + INDEX_MAPPINGS_BYTES);
        }
        return new ParsedFields(IndexMappings.EMPTY, bytes[0]);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> freezeMap(Map<?, ?> source, long[] bytes) {
        Map<String, Object> map = (Map<String, Object>) source;
        // Each entry accounts for its hash table slot as well as the linked entry itself.
        bytes[0] += MAP_BYTES + containerArrayBytes(map.size() * 2L) + MAP_ENTRY_BYTES * map.size();
        map.replaceAll((key, value) -> {
            bytes[0] += RamUsageEstimator.sizeOf(key);
            return freeze(value, bytes);
        });
        return Collections.unmodifiableMap(map);
    }

    @SuppressWarnings("unchecked")
    private static Object freeze(Object value, long[] bytes) {
        if (value instanceof Map<?, ?> map) {
            return freezeMap(map, bytes);
        }
        if (value instanceof List<?> list) {
            List<Object> values = (List<Object>) list;
            bytes[0] += LIST_BYTES + containerArrayBytes(values.size() * 2L);
            values.replaceAll(element -> freeze(element, bytes));
            return Collections.unmodifiableList(values);
        }
        Object scalar = value instanceof byte[] binary ? Base64.getEncoder().encodeToString(binary) : value;
        bytes[0] += RamUsageEstimator.sizeOfObject(scalar);
        return scalar;
    }

    private static long containerArrayBytes(long slots) {
        return RamUsageEstimator.alignObjectSize(RamUsageEstimator.NUM_BYTES_ARRAY_HEADER + slots * RamUsageEstimator.NUM_BYTES_OBJECT_REF);
    }

    private record ParsedFields(IndexMappings mappings, long bytes) {
    }

    private record CacheKey(MappingMetadata mapping) {
        @Override
        public boolean equals(Object other) {
            return other instanceof CacheKey key && mapping == key.mapping;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(mapping);
        }
    }
}

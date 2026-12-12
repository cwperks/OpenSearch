/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.plugins;

import org.opensearch.common.annotation.ExperimentalApi;

import java.util.Map;
import java.util.Optional;

/**
 * Immutable field definitions from one index mapping. The definitions represent raw metadata.
 * Plugins resolving user-provided field references must also apply the node's {@link FieldFilterProvider}.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public final class IndexMappings {
    static final IndexMappings EMPTY = new IndexMappings(Map.of());

    private final Map<String, Object> properties;

    IndexMappings(Map<String, Object> properties) {
        this.properties = properties;
    }

    /**
     * Returns the immutable top-level field definitions, keyed by field name.
     *
     * @return the mapping's {@code properties} section
     */
    public Map<String, Object> properties() {
        return properties;
    }

    /**
     * Looks up the definition of a field, including object fields and multi-fields.
     * For a field alias, the returned definition describes the alias itself, including its {@code path}.
     *
     * @param fieldName the field name, such as {@code title.keyword}
     * @return the immutable field definition, or empty if the field is absent
     */
    public Optional<Map<String, Object>> getFieldMapping(String fieldName) {
        Map<?, ?> fields = properties;
        while (true) {
            if (fields.get(fieldName) instanceof Map<?, ?> field) {
                return Optional.of(asFieldMapping(field));
            }
            int separator = fieldName.indexOf('.');
            if (separator < 0 || !(fields.get(fieldName.substring(0, separator)) instanceof Map<?, ?> parent)) {
                return Optional.empty();
            }

            if (parent.get("properties") instanceof Map<?, ?> children) {
                fields = children;
            } else if (parent.get("fields") instanceof Map<?, ?> multiFields) {
                fields = multiFields;
            } else {
                return Optional.empty();
            }
            fieldName = fieldName.substring(separator + 1);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asFieldMapping(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}

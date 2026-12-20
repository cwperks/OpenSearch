/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.common.settings;

import org.opensearch.common.Nullable;
import org.opensearch.core.xcontent.ToXContentObject;
import org.opensearch.core.xcontent.XContentBuilder;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Validation metadata for the cluster and index settings describe APIs.
 * @opensearch.internal
 */
public sealed interface SettingValidation extends ToXContentObject {
    /** The value type reported by the describe APIs. */
    String type();

    /** Suppressing unbounded parser sentinels can leave a setting with just its type. */
    static SettingValidation of(String type, @Nullable String min, @Nullable String max) {
        return min == null && max == null ? ofType(type) : new Range(type, min, max);
    }

    /** A setting with a known type and no declared bounds. */
    static SettingValidation ofType(String type) {
        return new TypeOnly(type);
    }

    /**
     * The parser declares a type without bounds or enumerated choices.
     * @opensearch.internal
     */
    record TypeOnly(String type) implements SettingValidation {
        public TypeOnly {
            Objects.requireNonNull(type);
        }
    }

    /**
     * Inclusive bounds. Either end may be open.
     * @opensearch.internal
     */
    record Range(String type, @Nullable String min, @Nullable String max) implements SettingValidation {
        public Range {
            Objects.requireNonNull(type);
            if (min == null && max == null) {
                throw new IllegalArgumentException("a range requires at least one bound");
            }
        }

        @Override
        public String toString() {
            return "SettingValidation{type=" + type + ", min=" + min + ", max=" + max + "}";
        }
    }

    /**
     * Canonical values in declaration order.
     * @opensearch.internal
     */
    record EnumValues(List<String> allowedValues) implements SettingValidation {
        public EnumValues {
            allowedValues = List.copyOf(allowedValues);
            if (allowedValues.isEmpty()) {
                throw new IllegalArgumentException("an enum requires at least one value");
            }
        }

        @Override
        public String type() {
            return "enum";
        }
    }

    @Override
    default XContentBuilder toXContent(XContentBuilder builder, Params params) throws IOException {
        builder.startObject().field("type", type());
        switch (this) {
            case TypeOnly ignored -> {
                // The type is the entire response for this variant.
            }
            case Range range -> {
                if (range.min() != null) {
                    builder.field("min", range.min());
                }
                if (range.max() != null) {
                    builder.field("max", range.max());
                }
            }
            case EnumValues values -> builder.field("allowed_values", values.allowedValues());
        }
        return builder.endObject();
    }
}

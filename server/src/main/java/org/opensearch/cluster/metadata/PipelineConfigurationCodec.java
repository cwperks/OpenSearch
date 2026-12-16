/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.cluster.metadata;

import org.opensearch.Version;
import org.opensearch.common.TriFunction;
import org.opensearch.common.annotation.InternalApi;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.ParseField;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.common.io.stream.StreamInput;
import org.opensearch.core.common.io.stream.StreamOutput;
import org.opensearch.core.xcontent.ContextParser;
import org.opensearch.core.xcontent.MediaType;
import org.opensearch.core.xcontent.ObjectParser;
import org.opensearch.core.xcontent.XContentBuilder;

import java.io.IOException;
import java.util.Map;

/**
 * Shared XContent and wire formats for ingest and search pipeline configurations.
 *
 * @opensearch.internal
 */
@InternalApi
public final class PipelineConfigurationCodec {
    private static final ObjectParser<Fields, Void> PARSER = new ObjectParser<>("pipeline_config", true, Fields::new);

    static {
        PARSER.declareString((fields, id) -> fields.id = id, new ParseField("id"));
        PARSER.declareField((parser, fields, context) -> {
            try (XContentBuilder builder = XContentBuilder.builder(parser.contentType().xContent())) {
                builder.generator().copyCurrentStructure(parser);
                fields.config = BytesReference.bytes(builder);
                fields.mediaType = builder.contentType();
                if (fields.mediaType instanceof XContentType == false) {
                    throw new IllegalArgumentException(
                        "PipelineConfiguration does not support media type [" + fields.mediaType.getClass() + "]"
                    );
                }
            }
        }, new ParseField("config"), ObjectParser.ValueType.OBJECT);
    }

    private PipelineConfigurationCodec() {}

    private static class Fields {
        private String id;
        private BytesReference config;
        private MediaType mediaType;
    }

    public static <T> ContextParser<Void, T> parser(TriFunction<String, BytesReference, MediaType, T> factory) {
        return (parser, context) -> {
            Fields fields = PARSER.apply(parser, context);
            return factory.apply(fields.id, fields.config, fields.mediaType);
        };
    }

    public static XContentBuilder toXContent(XContentBuilder builder, String id, Map<String, Object> config) throws IOException {
        return builder.startObject().field("id", id).field("config", config).endObject();
    }

    public static <T> T readFrom(StreamInput in, TriFunction<String, BytesReference, MediaType, T> factory) throws IOException {
        return factory.apply(
            in.readString(),
            in.readBytesReference(),
            in.getVersion().onOrAfter(Version.V_2_10_0) ? in.readMediaType() : in.readEnum(XContentType.class)
        );
    }

    public static void writeTo(StreamOutput out, String id, BytesReference config, MediaType mediaType) throws IOException {
        out.writeString(id);
        out.writeBytesReference(config);
        if (out.getVersion().onOrAfter(Version.V_2_10_0)) {
            mediaType.writeTo(out);
        } else {
            out.writeEnum((XContentType) mediaType);
        }
    }
}

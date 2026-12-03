/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.cluster.metadata;

import org.opensearch.common.compress.CompressedXContent;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.common.io.stream.NamedWriteableRegistry;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.test.OpenSearchTestCase;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class MappingMetadataTests extends OpenSearchTestCase {
    public void testImmutableSourcePreservesMappingContents() {
        var metadata = new MappingMetadata(
            "_doc",
            Map.of("_doc", Map.of("_meta", Map.of("values", Arrays.asList(null, List.of(Map.of("name", "original"))))))
        );

        var cached = metadata.sourceAsImmutableMap();
        assertEquals(metadata.sourceAsMap(), cached);
        assertSame(cached, metadata.sourceAsImmutableMap());
        assertThrows(UnsupportedOperationException.class, cached::clear);
        var meta = (Map<?, ?>) cached.get("_meta");
        assertThrows(UnsupportedOperationException.class, meta::clear);
        var values = (List<?>) meta.get("values");
        assertNull(values.getFirst());
        assertThrows(UnsupportedOperationException.class, values::clear);
        var nestedList = (List<?>) values.get(1);
        assertThrows(UnsupportedOperationException.class, nestedList::clear);
        assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) nestedList.getFirst())::clear);

        var mutable = metadata.sourceAsMap();
        ((List<?>) ((Map<?, ?>) mutable.get("_meta")).get("values")).clear();
        mutable.clear();
        assertEquals(cached, metadata.getSourceAsMap());
        metadata.getSourceAsMap().clear();
        assertEquals(metadata.sourceAsMap(), cached);
    }

    public void testConcurrentFirstAccessSharesParsedSource() throws Exception {
        var metadata = new MappingMetadata("_doc", Map.of("properties", Map.of("title", Map.of("type", "keyword"))));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        Callable<Map<String, Object>> readMapping = () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            return metadata.sourceAsImmutableMap();
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(readMapping);
            var second = executor.submit(readMapping);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertSame(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
    }

    public void testParsedSourceBelongsToEachMetadataInstance() throws Exception {
        var original = new MappingMetadata("_doc", Map.of("properties", Map.of("title", Map.of("type", "keyword"))));
        var registry = new NamedWriteableRegistry(List.of());
        var copy = copyWriteable(original, registry, MappingMetadata::new);
        var cached = original.sourceAsImmutableMap();
        assertEquals(original, copy);
        assertEquals(original.hashCode(), copy.hashCode());
        var roundTrip = copyWriteable(original, registry, MappingMetadata::new);
        assertEquals(original, roundTrip);
        assertEquals(cached, roundTrip.sourceAsImmutableMap());
        assertNotSame(cached, roundTrip.sourceAsImmutableMap());

        var updated = new MappingMetadata("_doc", Map.of("properties", Map.of("message", Map.of("type", "text"))));
        assertEquals(updated.sourceAsMap(), updated.sourceAsImmutableMap());
        assertNotEquals(cached, updated.sourceAsImmutableMap());
        assertSame(cached, original.sourceAsImmutableMap());
    }

    public void testEmbeddedBinaryUsesJsonRepresentation() throws Exception {
        try (XContentBuilder builder = XContentFactory.smileBuilder()) {
            builder.startObject().startObject("_doc").field("binary", new byte[] { 1, 2, 3 }).endObject().endObject();
            var metadata = new MappingMetadata(new CompressedXContent(BytesReference.bytes(builder)));
            assertArrayEquals(new byte[] { 1, 2, 3 }, (byte[]) metadata.sourceAsMap().get("binary"));
            assertEquals(Map.of("binary", "AQID"), metadata.sourceAsImmutableMap());
        }
    }
}

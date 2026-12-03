/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.plugins;

import org.opensearch.Version;
import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.cluster.metadata.MappingMetadata;
import org.opensearch.common.compress.CompressedXContent;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.test.OpenSearchTestCase;

import java.util.List;
import java.util.Map;

public class FieldMappingsLookupTests extends OpenSearchTestCase {
    public void testSharesImmutablePropertiesFromTheSameMapping() throws Exception {
        var lookup = new FieldMappingsLookup(Settings.EMPTY);
        try (var builder = XContentFactory.smileBuilder()) {
            builder.startObject().startObject("_doc");
            builder.field("dynamic", false);
            builder.startObject("properties").startObject("title").field("type", "keyword");
            builder.startArray("values").nullValue().startObject().field("binary", new byte[] { 1, 2, 3 }).endObject().endArray();
            builder.endObject().endObject().endObject().endObject();

            var metadata = metadata(new MappingMetadata(new CompressedXContent(BytesReference.bytes(builder))), 1);
            var fields = lookup.getFieldMappings(metadata);
            assertSame(fields, lookup.getFieldMappings(IndexMetadata.builder(metadata).build()));
            assertEquals(1, fields.size());
            assertThrows(UnsupportedOperationException.class, fields::clear);
            var title = (Map<?, ?>) fields.get("title");
            assertEquals("keyword", title.get("type"));
            assertThrows(UnsupportedOperationException.class, title::clear);
            var values = (List<?>) title.get("values");
            assertNull(values.getFirst());
            assertThrows(UnsupportedOperationException.class, values::clear);
            var embedded = (Map<?, ?>) values.get(1);
            assertEquals("AQID", embedded.get("binary"));
            assertThrows(UnsupportedOperationException.class, embedded::clear);
        }
    }

    public void testReadsTheRequestedMappingVersionInEitherOrder() {
        var old = metadata(mapping("keyword"), 1);
        var updated = metadata(mapping("text"), 2);

        var lookup = new FieldMappingsLookup(Settings.EMPTY);
        var newFields = lookup.getFieldMappings(updated);
        var oldFields = lookup.getFieldMappings(old);
        assertEquals(Map.of("title", Map.of("type", "keyword")), oldFields);
        assertEquals(Map.of("title", Map.of("type", "text")), newFields);
        assertSame(newFields, lookup.getFieldMappings(updated));
        assertSame(oldFields, lookup.getFieldMappings(old));

        var freshLookup = new FieldMappingsLookup(Settings.EMPTY);
        assertEquals(oldFields, freshLookup.getFieldMappings(old));
        assertEquals(newFields, freshLookup.getFieldMappings(updated));
        assertEquals(oldFields, freshLookup.getFieldMappings(old));
    }

    public void testEvictsFieldMappingsUnderHeapBudget() {
        var lookup = lookupWithBudget("4kb");
        var first = metadata(mapping("keyword"), 1);
        var firstFields = lookup.getFieldMappings(first);
        assertSame(firstFields, lookup.getFieldMappings(first));
        for (int i = 0; i < 20; i++) {
            lookup.getFieldMappings(metadata(mapping("text"), i));
        }
        var reloaded = lookup.getFieldMappings(first);
        assertEquals(firstFields, reloaded);
        assertNotSame(firstFields, reloaded);
    }

    public void testZeroBudgetDisablesCachingAndMissingFieldsAreEmpty() {
        var lookup = lookupWithBudget("0b");
        var metadata = metadata(mapping("keyword"), 1);
        assertNotSame(lookup.getFieldMappings(metadata), lookup.getFieldMappings(metadata));
        assertTrue(lookup.getFieldMappings(metadata(null, 1)).isEmpty());
        assertTrue(lookup.getFieldMappings(metadata(new MappingMetadata("_doc", Map.of("dynamic", false)), 1)).isEmpty());
    }

    private static FieldMappingsLookup lookupWithBudget(String budget) {
        return new FieldMappingsLookup(Settings.builder().put(FieldMappingsLookup.CACHE_SIZE.getKey(), budget).build());
    }

    private static MappingMetadata mapping(String type) {
        return new MappingMetadata("_doc", Map.of("properties", Map.of("title", Map.of("type", type))));
    }

    private static IndexMetadata metadata(MappingMetadata mapping, long mappingVersion) {
        var builder = IndexMetadata.builder("index")
            .settings(Settings.builder().put(IndexMetadata.SETTING_VERSION_CREATED, Version.CURRENT))
            .numberOfShards(1)
            .numberOfReplicas(0)
            .mappingVersion(mappingVersion);
        if (mapping != null) {
            builder.putMapping(mapping);
        }
        return builder.build();
    }
}

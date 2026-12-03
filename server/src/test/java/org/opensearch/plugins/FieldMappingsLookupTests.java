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
            var mappings = lookup.forIndex(metadata);
            assertSame(mappings, lookup.forIndex(IndexMetadata.builder(metadata).build()));
            var fields = mappings.properties();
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
        var newFields = lookup.forIndex(updated);
        var oldFields = lookup.forIndex(old);
        assertEquals(Map.of("title", Map.of("type", "keyword")), oldFields.properties());
        assertEquals(Map.of("title", Map.of("type", "text")), newFields.properties());
        assertSame(newFields, lookup.forIndex(updated));
        assertSame(oldFields, lookup.forIndex(old));

        var freshLookup = new FieldMappingsLookup(Settings.EMPTY);
        assertEquals(oldFields.properties(), freshLookup.forIndex(old).properties());
        assertEquals(newFields.properties(), freshLookup.forIndex(updated).properties());
        assertEquals(oldFields.properties(), freshLookup.forIndex(old).properties());
    }

    public void testLooksUpSingleFieldsByPath() {
        var keyword = Map.of("type", "keyword");
        var alias = Map.of("type", "alias", "path", "book.title.exact");
        var mapping = new MappingMetadata(
            "_doc",
            Map.of(
                "properties",
                Map.of(
                    "book",
                    Map.of("properties", Map.of("title", Map.of("type", "text", "fields", Map.of("exact", keyword)))),
                    "title_alias",
                    alias,
                    "dotted.name",
                    keyword
                )
            )
        );
        var mappings = new FieldMappingsLookup(Settings.EMPTY).forIndex(metadata(mapping, 1));
        assertEquals("text", mappings.getFieldMapping("book.title").orElseThrow().get("type"));
        assertEquals(keyword, mappings.getFieldMapping("book.title.exact").orElseThrow());
        assertEquals(keyword, mappings.getFieldMapping("dotted.name").orElseThrow());
        assertEquals(alias, mappings.getFieldMapping("title_alias").orElseThrow());
        assertTrue(mappings.getFieldMapping("book.missing").isEmpty());
        assertTrue(mappings.getFieldMapping("book.title.exact.missing").isEmpty());
    }

    public void testEvictsFieldMappingsUnderHeapBudget() {
        var lookup = lookupWithBudget("4kb");
        var first = metadata(mapping("keyword"), 1);
        var firstFields = lookup.forIndex(first);
        assertSame(firstFields, lookup.forIndex(first));
        for (int i = 0; i < 20; i++) {
            lookup.forIndex(metadata(mapping("text"), i));
        }
        var reloaded = lookup.forIndex(first);
        assertEquals(firstFields.properties(), reloaded.properties());
        assertNotSame(firstFields, reloaded);
    }

    public void testZeroBudgetDisablesCachingAndMissingFieldsAreEmpty() {
        var lookup = lookupWithBudget("0b");
        var metadata = metadata(mapping("keyword"), 1);
        assertNotSame(lookup.forIndex(metadata), lookup.forIndex(metadata));
        assertTrue(lookup.forIndex(metadata(null, 1)).properties().isEmpty());
        assertTrue(lookup.forIndex(metadata(new MappingMetadata("_doc", Map.of("dynamic", false)), 1)).properties().isEmpty());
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

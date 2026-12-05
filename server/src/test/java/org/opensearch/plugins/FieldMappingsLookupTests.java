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
import org.opensearch.search.indexaware.IndexMappingSourceCache;
import org.opensearch.test.OpenSearchTestCase;

import java.util.List;
import java.util.Map;

public class FieldMappingsLookupTests extends OpenSearchTestCase {
    public void testSharesImmutablePropertiesFromTheSameMapping() throws Exception {
        var lookup = new FieldMappingsLookup(new IndexMappingSourceCache());
        try (var builder = XContentFactory.smileBuilder()) {
            builder.startObject().startObject("_doc");
            builder.field("dynamic", false);
            builder.startObject("properties").startObject("title").field("type", "keyword");
            builder.startArray("values").nullValue().startObject().field("binary", new byte[] { 1, 2, 3 }).endObject().endArray();
            builder.endObject().endObject().endObject().endObject();

            var metadata = metadata(new MappingMetadata(new CompressedXContent(BytesReference.bytes(builder))), 1);
            var mappings = lookup.forIndex(metadata);
            assertSame(mappings.properties(), lookup.forIndex(IndexMetadata.builder(metadata).build()).properties());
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

        var lookup = new FieldMappingsLookup(new IndexMappingSourceCache());
        var newFields = lookup.forIndex(updated);
        var oldFields = lookup.forIndex(old);
        assertEquals(Map.of("title", Map.of("type", "keyword")), oldFields.properties());
        assertEquals(Map.of("title", Map.of("type", "text")), newFields.properties());
        assertSame(newFields.properties(), lookup.forIndex(updated).properties());

        var freshLookup = new FieldMappingsLookup(new IndexMappingSourceCache());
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
        var mappings = new FieldMappingsLookup(new IndexMappingSourceCache()).forIndex(metadata(mapping, 1));
        assertEquals("text", mappings.getFieldMapping("book.title").orElseThrow().get("type"));
        assertEquals(keyword, mappings.getFieldMapping("book.title.exact").orElseThrow());
        assertEquals(keyword, mappings.getFieldMapping("dotted.name").orElseThrow());
        assertEquals(alias, mappings.getFieldMapping("title_alias").orElseThrow());
        assertTrue(mappings.getFieldMapping("book.missing").isEmpty());
        assertTrue(mappings.getFieldMapping("book.title.exact.missing").isEmpty());
    }

    public void testZeroBudgetDisablesCachingAndMissingFieldsAreEmpty() {
        var settings = Settings.builder().put(IndexMappingSourceCache.SIZE_SETTING.getKey(), "0b").build();
        var lookup = new FieldMappingsLookup(new IndexMappingSourceCache(settings));
        var metadata = metadata(mapping("keyword"), 1);
        assertNotSame(lookup.forIndex(metadata).properties(), lookup.forIndex(metadata).properties());
        assertTrue(lookup.forIndex(metadata(null, 1)).properties().isEmpty());
        assertTrue(lookup.forIndex(metadata(new MappingMetadata("_doc", Map.of("dynamic", false)), 1)).properties().isEmpty());
    }

    private static MappingMetadata mapping(String type) {
        return new MappingMetadata("_doc", Map.of("properties", Map.of("title", Map.of("type", type))));
    }

    private static IndexMetadata metadata(MappingMetadata mapping, long mappingVersion) {
        var builder = IndexMetadata.builder("index")
            .settings(
                Settings.builder()
                    .put(IndexMetadata.SETTING_VERSION_CREATED, Version.CURRENT)
                    .put(IndexMetadata.SETTING_INDEX_UUID, "lookup-test-uuid")
            )
            .numberOfShards(1)
            .numberOfReplicas(0)
            .mappingVersion(mappingVersion);
        if (mapping != null) {
            builder.putMapping(mapping);
        }
        return builder.build();
    }
}

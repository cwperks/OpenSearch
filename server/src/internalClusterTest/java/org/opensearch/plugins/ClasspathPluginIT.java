/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.plugins;

import org.opensearch.Version;
import org.opensearch.cluster.metadata.IndexNameExpressionResolver;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.common.io.stream.NamedWriteableRegistry;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.env.Environment;
import org.opensearch.env.NodeEnvironment;
import org.opensearch.repositories.RepositoriesService;
import org.opensearch.script.ScriptService;
import org.opensearch.search.SearchService;
import org.opensearch.test.OpenSearchIntegTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;
import org.opensearch.watcher.ResourceWatcherService;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.hamcrest.Matchers.equalTo;

@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.TEST, numDataNodes = 0)
public class ClasspathPluginIT extends OpenSearchIntegTestCase {

    public interface SampleExtension {}

    public static class SampleExtensiblePlugin extends Plugin implements ExtensiblePlugin {
        private FieldMappingsLookup fieldMappingsLookup;

        public SampleExtensiblePlugin() {}

        @Override
        public Collection<Object> createComponents(
            Client client,
            ClusterService clusterService,
            ThreadPool threadPool,
            ResourceWatcherService resourceWatcherService,
            ScriptService scriptService,
            NamedXContentRegistry xContentRegistry,
            Environment environment,
            NodeEnvironment nodeEnvironment,
            NamedWriteableRegistry namedWriteableRegistry,
            IndexNameExpressionResolver indexNameExpressionResolver,
            Supplier<RepositoriesService> repositoriesServiceSupplier,
            PluginComponentRegistry registry
        ) {
            fieldMappingsLookup = registry.getComponent(FieldMappingsLookup.class).orElseThrow();
            return List.of();
        }

        @Override
        public void loadExtensions(ExtensiblePlugin.ExtensionLoader loader) {
            int nLoaded = 0;
            for (SampleExtension e : loader.loadExtensions(SampleExtension.class)) {
                nLoaded++;
            }

            assertThat(nLoaded, equalTo(1));
        }
    }

    public static class SampleExtendingPlugin extends Plugin implements SampleExtension {
        public SampleExtendingPlugin() {}
    };

    @Override
    protected Collection<PluginInfo> additionalNodePlugins() {
        return List.of(
            new PluginInfo(
                SampleExtensiblePlugin.class.getName(),
                "classpath plugin",
                "NA",
                Version.CURRENT,
                "1.8",
                SampleExtensiblePlugin.class.getName(),
                null,
                Collections.emptyList(),
                false
            ),
            new PluginInfo(
                SampleExtendingPlugin.class.getName(),
                "classpath plugin",
                "NA",
                Version.CURRENT,
                "1.8",
                SampleExtendingPlugin.class.getName(),
                null,
                List.of(SampleExtensiblePlugin.class.getName()),
                false
            )
        );
    }

    public void testPluginExtensionWithClasspathPlugins() throws IOException {
        internalCluster().startNode();
    }

    public void testPluginCanLookUpFieldMappingsFromIndexMetadata() {
        String node = internalCluster().startNode();
        assertTrue(prepareCreate("mapping-lookup").setMapping("title", "type=keyword").get().isAcknowledged());
        var metadata = internalCluster().getInstance(ClusterService.class, node).state().metadata().index("mapping-lookup");
        var plugin = internalCluster().getInstance(PluginsService.class, node).filterPlugins(SampleExtensiblePlugin.class).getFirst();

        var mappings = plugin.fieldMappingsLookup.forIndex(metadata);
        assertEquals(Map.of("type", "keyword"), mappings.getFieldMapping("title").orElseThrow());
        var searchCache = internalCluster().getInstance(SearchService.class, node).getIndexMappingSourceCache();
        assertSame(mappings.properties(), searchCache.getFieldMappings(metadata));
    }
}

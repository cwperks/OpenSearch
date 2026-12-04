/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.extensions;

import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.FeatureFlags;
import org.opensearch.test.OpenSearchIntegTestCase;
import org.opensearch.transport.TransportService;

@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.TEST, numDataNodes = 0)
public class ExtensionsManagerIT extends OpenSearchIntegTestCase {

    @Override
    protected Settings featureFlagSettings() {
        return Settings.builder().put(super.featureFlagSettings()).put(FeatureFlags.EXTENSIONS, "true").build();
    }

    public void testExtensionsHandlersAreNotRegistered() {
        String nodeName = internalCluster().startNode();

        assertTrue(FeatureFlags.isEnabled(FeatureFlags.EXTENSIONS));
        var transportService = internalCluster().getInstance(TransportService.class, nodeName);
        assertNull(transportService.getRequestHandler(ExtensionsManager.REQUEST_EXTENSION_REGISTER_REST_ACTIONS));
        assertNull(transportService.getRequestHandler(ExtensionsManager.REQUEST_EXTENSION_REGISTER_TRANSPORT_ACTIONS));
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.rest.action.list;

import org.opensearch.rest.RestParameter;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.test.rest.FakeRestRequest;

import java.util.Map;

public class RestIndicesListActionTests extends OpenSearchTestCase {
    private final RestIndicesListAction action = new RestIndicesListAction(null, null);

    public void testPageSizeBounds() {
        for (var route : action.routes()) {
            var size = route.parameters().stream().filter(p -> p.getKey().equals("size")).findFirst().orElseThrow();
            assertEquals(new RestParameter.IntRange(1, 5000), size.constraint().orElseThrow());
            assertEquals(500, size.defaultValue().orElseThrow());
        }
        assertEquals(500, action.validateAndGetPageParams(new FakeRestRequest()).getSize());
        assertEquals(1, action.validateAndGetPageParams(new FakeRestRequest(Map.of("size", "1"))).getSize());
        assertEquals(5000, action.validateAndGetPageParams(new FakeRestRequest(Map.of("size", "5000"))).getSize());
        expectThrows(IllegalArgumentException.class, () -> action.validateAndGetPageParams(new FakeRestRequest(Map.of("size", "0"))));
        expectThrows(IllegalArgumentException.class, () -> action.validateAndGetPageParams(new FakeRestRequest(Map.of("size", "5001"))));
    }
}

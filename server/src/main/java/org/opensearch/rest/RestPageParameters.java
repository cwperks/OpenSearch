/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.rest;

import org.opensearch.action.pagination.PageParams;
import org.opensearch.common.annotation.ExperimentalApi;

import java.util.List;
import java.util.Set;

/**
 * The parameters shared by paginated REST routes. Each API chooses its page size bounds
 * and defaults, and validates its own continuation tokens.
 *
 * @opensearch.experimental
 */
@ExperimentalApi
public final class RestPageParameters {
    private static final RestParameter<String> SORT = RestParameter.stringParam(
        PageParams.PARAM_SORT,
        Set.of(PageParams.PARAM_ASC_SORT_VALUE, PageParams.PARAM_DESC_SORT_VALUE)
    );
    private static final RestParameter<String> NEXT_TOKEN = RestParameter.simpleString(PageParams.PARAM_NEXT_TOKEN);

    private final RestParameter<Integer> size;

    /** Creates page parameters with inclusive size bounds. */
    public RestPageParameters(int minimumSize, int maximumSize) {
        size = RestParameter.intParam(PageParams.PARAM_SIZE).withMin(minimumSize).withMax(maximumSize);
    }

    /** Returns the declarations to register on each paginated route. */
    public List<RestParameter<?>> parameters() {
        return List.of(size, SORT, NEXT_TOKEN);
    }

    /** Exposes the handler's defaults on the route for introspection. */
    public List<RestParameter<?>> parameters(String defaultSort, int defaultSize) {
        return List.of(size.withDefault(defaultSize), SORT.withDefault(defaultSort), NEXT_TOKEN);
    }

    /** Reads the declared parameters, leaving the token opaque to the parser. */
    public PageParams parse(RestRequest request, String defaultSort, int defaultSize) {
        return new PageParams(request.param(NEXT_TOKEN), request.param(SORT, defaultSort), request.param(size, defaultSize));
    }
}

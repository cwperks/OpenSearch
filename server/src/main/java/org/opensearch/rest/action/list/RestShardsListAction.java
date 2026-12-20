/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.rest.action.list;

import org.opensearch.action.pagination.PageParams;
import org.opensearch.action.pagination.ShardPaginationStrategy;
import org.opensearch.rest.RestPageParameters;
import org.opensearch.rest.RestRequest;
import org.opensearch.rest.action.cat.RestShardsAction;

import java.util.List;
import java.util.Objects;

import static org.opensearch.rest.RestRequest.Method.GET;

/**
 * _list API action to output shards in pages.
 *
 * @opensearch.api
 */
public class RestShardsListAction extends RestShardsAction {

    protected static final int MAX_SUPPORTED_LIST_SHARDS_PAGE_SIZE = 20000;
    protected static final int MIN_SUPPORTED_LIST_SHARDS_PAGE_SIZE = 2000;
    private static final RestPageParameters PAGINATION = new RestPageParameters(
        MIN_SUPPORTED_LIST_SHARDS_PAGE_SIZE,
        MAX_SUPPORTED_LIST_SHARDS_PAGE_SIZE
    );

    @Override
    public List<Route> routes() {
        var parameters = PAGINATION.parameters(defaultSort(), defaultPageSize());
        return List.of(new Route(GET, "/_list/shards", parameters), new Route(GET, "/_list/shards/{index}", parameters));
    }

    @Override
    public String getName() {
        return "list_shards_action";
    }

    @Override
    protected void documentation(StringBuilder sb) {
        sb.append("/_list/shards\n");
        sb.append("/_list/shards/{index}\n");
    }

    @Override
    public boolean isActionPaginated() {
        return true;
    }

    @Override
    protected PageParams validateAndGetPageParams(RestRequest restRequest) {
        PageParams pageParams = PAGINATION.parse(restRequest, defaultSort(), defaultPageSize());
        // Next Token in the request will be validated by the ShardStrategyToken itself.
        if (Objects.nonNull(pageParams.getRequestedToken())) {
            ShardPaginationStrategy.ShardStrategyToken.validateShardStrategyToken(pageParams.getRequestedToken());
        }
        return pageParams;
    }

    @Override
    protected int defaultPageSize() {
        return MIN_SUPPORTED_LIST_SHARDS_PAGE_SIZE;
    }
}

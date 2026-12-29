/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.tasks;

import org.opensearch.common.annotation.ExperimentalApi;
import org.opensearch.core.tasks.TaskCancelledException;

/** Local execution outcome, independent of response delivery or individual shard failures. */
@ExperimentalApi
public enum TaskOutcome {
    SUCCESS,
    FAILURE,
    CANCELLED,
    UNKNOWN;

    /** A cancellation request alone does not establish that the task failed due to cancellation. */
    public static TaskOutcome fromFailure(Throwable failure) {
        return failure instanceof TaskCancelledException ? CANCELLED : FAILURE;
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.wlm;

import org.opensearch.wlm.stats.WorkloadGroupState;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * This class is used to decouple {@link WorkloadGroupService} and {@link org.opensearch.wlm.cancellation.WorkloadGroupTaskCancellationService} to share the
 * {@link WorkloadGroupState}s
 */
public class WorkloadGroupsStateAccessor {
    // Concurrent: the cluster-applier thread updates while request threads read.
    private final Map<String, WorkloadGroupState> workloadGroupStateMap;
    private final WorkloadGroupState ungroupedState;

    public WorkloadGroupsStateAccessor() {
        this(new ConcurrentHashMap<>());
    }

    public WorkloadGroupsStateAccessor(Map<String, WorkloadGroupState> workloadGroupStateMap) {
        this.workloadGroupStateMap = workloadGroupStateMap;
        // Stats and resource usage tracking share the historical key, not a configured workload group.
        this.ungroupedState = workloadGroupStateMap.computeIfAbsent(
            WorkloadGroupTask.DEFAULT_WORKLOAD_GROUP_ID_SUPPLIER.get(),
            ignored -> new WorkloadGroupState()
        );
    }

    /**
     * returns the workload groups state
     */
    public Map<String, WorkloadGroupState> getWorkloadGroupStateMap() {
        return workloadGroupStateMap;
    }

    /**
     * Returns accounting state, counting missing and unknown group IDs as ungrouped.
     */
    public WorkloadGroupState getWorkloadGroupState(String workloadGroupId) {
        return workloadGroupId == null ? ungroupedState : workloadGroupStateMap.getOrDefault(workloadGroupId, ungroupedState);
    }

    /**
     * adds new WorkloadGroupState against given workloadGroupId
     * @param workloadGroupId
     */
    public void addNewWorkloadGroup(String workloadGroupId) {
        this.workloadGroupStateMap.putIfAbsent(workloadGroupId, new WorkloadGroupState());
    }

    /**
     * removes WorkloadGroupState against given workloadGroupId
     * @param workloadGroupId
     */
    public void removeWorkloadGroup(String workloadGroupId) {
        this.workloadGroupStateMap.remove(workloadGroupId);
    }
}

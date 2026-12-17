/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

package org.opensearch.ingest;

import org.opensearch.action.index.IndexRequest;
import org.opensearch.common.logging.LogConfigurator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Measures grouping and splitting a bulk request, excluding request construction and pipeline execution. */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(2)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
public class IngestBatchGroupingBenchmark {
    static {
        LogConfigurator.setNodeName("ingest-batch-grouping-benchmark");
    }

    @Param({ "100", "1000" })
    public int bulkSize;

    @Param({ "1", "100" })
    public int indices;

    @Param({ "1", "2", "3" })
    public int pipelines;

    private List<IndexRequestWrapper> requests;

    @Setup
    public void setup() {
        requests = new ArrayList<>(bulkSize);
        for (int slot = 0; slot < bulkSize; slot++) {
            IndexRequest request = new IndexRequest("events-" + (slot % indices));
            List<IngestPipelineInfo> chain = new ArrayList<>();
            chain.add(new IngestPipelineInfo("normalize", IngestPipelineType.DEFAULT));
            if (pipelines >= 2) {
                chain.add(new IngestPipelineInfo("enrich", IngestPipelineType.FINAL));
            }
            if (pipelines == 3) {
                chain.add(new IngestPipelineInfo("system", IngestPipelineType.SYSTEM_FINAL));
            }
            requests.add(new IndexRequestWrapper(slot, 0, request, request, chain));
        }
    }

    @Benchmark
    public List<List<IndexRequestWrapper>> prepareBatches() {
        return IngestService.prepareBatches(bulkSize, requests);
    }
}

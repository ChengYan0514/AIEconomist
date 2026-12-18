package com.paperflow.job;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

class JobWorkerTest {
    @Test
    void dispatchesTheWholeBatchOnlyToTheRegisteredHandler() {
        JobHandler parse = batch -> fail("Unexpected parse job");
        var matched = new ArrayList<List<ClaimedJob>>();
        var worker = new JobWorker(Map.of(JobKind.PARSE, parse, JobKind.MATCH, matched::add));
        var batch = List.of(claim(1), claim(2));

        worker.process(JobKind.MATCH, batch);

        assertThat(matched).containsExactly(batch);
    }

    @Test
    void doesNotRouteAnotherQueueToARegisteredHandler() {
        JobHandler parse = batch -> fail("Unexpected parse job");
        var worker = new JobWorker(Map.of(JobKind.PARSE, parse));

        assertThatThrownBy(() -> worker.process(JobKind.VECTORIZE, List.of()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("VECTORIZE");
    }

    private ClaimedJob claim(int sequence) {
        return new ClaimedJob(UUID.randomUUID(), JobKind.MATCH, sequence, "title", "p" + sequence, 1L, 1L,
                "{}", "RUNNING", null, null, "actor");
    }
}

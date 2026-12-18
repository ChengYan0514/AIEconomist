package com.paperflow.openalex;

import com.paperflow.job.*;
import com.paperflow.job.JobExecution.Outcome;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MatchHandler implements JobHandler {
    private final OpenAlexService openAlex;
    private final JobJson json;
    private final JobExecution execution;

    public MatchHandler(OpenAlexService openAlex, JobJson json, JobExecution execution) {
        this.openAlex = openAlex;
        this.json = json;
        this.execution = execution;
    }

    @Override
    public void run(List<ClaimedJob> batch) {
        Map<String, OpenAlexService.MatchPlan> plan;
        try {
            var versions = new LinkedHashMap<String, Long>();
            batch.forEach(claim -> versions.put(claim.paperId(), claim.recordVersion()));
            plan = openAlex.plan(versions);
        } catch (RuntimeException error) {
            batch.forEach(claim -> execution.run(claim, () -> { throw error; }));
            return;
        }
        for (var claim : batch) {
            var item = claim.item();
            execution.run(claim, () -> match(item, claim.username(), plan.get(item.paperId())));
        }
    }

    private void match(JobItem item, String actor, OpenAlexService.MatchPlan plan) {
        var result = openAlex.match(plan, item.recordVersion(), () -> execution.check(item), matched ->
                execution.completed(item, actor, new Outcome("SUCCEEDED", matched.message(), json.write(matched), null, null)));
        if (!result.matched()) {
            execution.completed(item, actor, new Outcome("SKIPPED", result.message(), json.write(result), null, null));
        }
    }
}

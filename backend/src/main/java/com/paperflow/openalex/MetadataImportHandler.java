package com.paperflow.openalex;

import com.paperflow.job.*;
import com.paperflow.job.JobExecution.Outcome;

import java.util.List;
import java.util.Map;

public final class MetadataImportHandler implements JobHandler {
    private final OpenAlexService openAlex;
    private final JobJson json;
    private final JobExecution execution;

    public MetadataImportHandler(OpenAlexService openAlex, JobJson json, JobExecution execution) {
        this.openAlex = openAlex;
        this.json = json;
        this.execution = execution;
    }

    @Override
    public void run(List<ClaimedJob> batch) {
        for (var claim : batch) {
            execution.run(claim, () -> importWorks(claim.item(), claim.username()));
        }
    }

    private void importWorks(JobItem item, String actor) {
        JobRequest request = json.read(item.input(), JobRequest.class);
        long imported = openAlex.importWorks(request.sourceId(), request.yearFrom(), request.yearTo(),
                () -> execution.check(item), () -> execution.fence(item));
        execution.completed(item, actor, new Outcome("SUCCEEDED", "已导入 " + imported + " 条作品元数据",
                json.write(Map.of("imported", imported)), null, null));
    }
}

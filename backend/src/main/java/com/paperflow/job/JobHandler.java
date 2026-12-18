package com.paperflow.job;

import java.util.List;

@FunctionalInterface
public interface JobHandler {
    void run(List<ClaimedJob> batch);
}

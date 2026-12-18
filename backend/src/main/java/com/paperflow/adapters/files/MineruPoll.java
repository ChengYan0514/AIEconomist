package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.paperflow.fulltext.ParseTask;
import com.paperflow.paper.model.PaperConflict;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

final class MineruPoll {
    private final ReentrantLock lock = new ReentrantLock();
    private final MineruHttp http;
    private final URI base;
    private final String taskId;
    private long renewed;
    private JsonNode status;
    private IOException failure;

    MineruPoll(MineruHttp http, URI base, String taskId) {
        this.http = http;
        this.base = base;
        this.taskId = taskId;
    }

    JsonNode file(ParseTask task, long deadline) throws IOException, InterruptedException {
        if (!lock.tryLock(MineruHttp.remaining(deadline).toNanos(), TimeUnit.NANOSECONDS)) {
            MineruHttp.remaining(deadline);
            throw new IOException("等待 MinerU 状态查询超时");
        }
        try {
            if (renewed == 0 || System.nanoTime() - renewed >= TimeUnit.SECONDS.toNanos(1)) refresh(deadline);
            MineruHttp.remaining(deadline);
            if (failure != null) throw failure;
            if (status == null) throw new PaperConflict("REMOTE_TASK_MISSING", "MinerU 任务已不可查询，请先核对远端任务");
            return findFile(task.fileId());
        } finally {
            lock.unlock();
        }
    }

    private void refresh(long deadline) throws InterruptedException {
        try {
            status = http.status(base, taskId, deadline);
            if (status != null && (!taskId.equals(status.path("task_id").textValue()) || !status.path("files").isArray())) {
                throw new IOException("MinerU 返回的状态与原任务不符");
            }
            failure = null;
        } catch (IOException error) {
            // A paper running out of time must not cache a failure for its siblings.
            if (System.nanoTime() >= deadline) return;
            failure = error;
        }
        renewed = System.nanoTime();
    }

    private JsonNode findFile(String id) throws IOException {
        JsonNode found = null;
        for (var file : status.path("files")) {
            if (!id.equals(file.path("file_id").textValue())) continue;
            if (found != null) throw new IOException("MinerU 状态包含重复的文件 ID");
            found = file;
        }
        if (found == null) throw new IOException("MinerU 状态缺少原任务的文件");
        return found;
    }
}

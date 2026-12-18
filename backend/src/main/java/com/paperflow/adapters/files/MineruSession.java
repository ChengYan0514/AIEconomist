package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.paperflow.adapters.files.MineruSubmission.Source;
import com.paperflow.fulltext.ParseTask;
import com.paperflow.fulltext.PdfParser.Input;
import com.paperflow.fulltext.PdfParser.Profile;
import com.paperflow.paper.model.PaperConflict;
import com.paperflow.settings.ServiceSettings.MineruConfig;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class MineruSession implements AutoCloseable {
    private final MineruConfig current;
    private final FileStorage files;
    private final MineruHttp http;
    private final MineruSubmission submissions;
    private final URI base;
    private final ExecutorService workers;
    private final ConcurrentHashMap<String, MineruPoll> polls = new ConcurrentHashMap<>();

    MineruSession(MineruConfig current, int size, FileStorage files, MineruHttp http, MineruSubmission submissions) {
        this.current = current;
        this.files = files;
        this.http = http;
        this.submissions = submissions;
        this.base = MineruDeployment.base(current.url());
        workers = Executors.newFixedThreadPool(size);
    }

    void prepare(Input input, Profile expected, List<Source> fresh) {
        try {
            if (!expected.equals(input.profile())) throw new PaperConflict("PARSER_CHANGED", "解析配置已变化，请重试");
            if (input.previous() != null && input.previous().submissionPending()) {
                throw new PaperConflict("REMOTE_SUBMISSION_UNKNOWN", "MinerU 提交结果未知，请先核对远端任务");
            }
            var pdf = files.original(input.paper());
            long deadline = input.started() + current.timeout().toNanos();
            MineruHttp.remaining(deadline);
            var source = new Source(input, pdf, UUID.randomUUID() + ".pdf", Files.size(pdf), deadline);
            if (input.previous() == null) {
                fresh.add(source);
            } else {
                workers.execute(() -> run(source, () -> resume(source)));
            }
        } catch (IOException | RuntimeException failure) {
            input.completion().accept(failure, 0);
        }
    }

    void submit(List<Source> sources) throws InterruptedException {
        var marked = sources.stream().filter(this::markSubmission).toList();
        if (marked.isEmpty()) return;
        MineruSubmission.Receipt receipt;
        try {
            receipt = submissions.submit(base, current.tier(), marked);
        } catch (IOException | RuntimeException failure) {
            marked.forEach(source -> source.input().completion().accept(failure, source.deadline()));
            return;
        }
        for (Source source : marked) {
            workers.execute(() -> run(source, () -> start(source, receipt)));
        }
    }

    private boolean markSubmission(Source source) {
        try {
            MineruHttp.remaining(source.deadline());
            source.input().remember().accept(new ParseTask(null, null, false));
            return true;
        } catch (IOException | RuntimeException failure) {
            source.input().completion().accept(failure, source.deadline());
            return false;
        }
    }

    private void resume(Source source) throws IOException, InterruptedException {
        var task = source.input().previous();
        var status = status(source, task);
        if (terminalFailure(status.path("status").asText())) {
            source.input().remember().accept(new ParseTask(null, null, false));
            start(source, submissions.submit(base, current.tier(), List.of(source)));
        } else {
            download(source, task, status);
        }
    }

    private void start(Source source, MineruSubmission.Receipt receipt) throws IOException, InterruptedException {
        var file = receipt.file(source);
        source.input().remember().accept(file.task());
        download(source, file.task(), file.status());
    }

    private JsonNode status(Source source, ParseTask task) throws IOException, InterruptedException {
        return polls.computeIfAbsent(task.taskId(), id -> new MineruPoll(http, base, id)).file(task, source.deadline());
    }

    private void download(Source source, ParseTask task, JsonNode file) throws IOException, InterruptedException {
        while (true) {
            var remaining = MineruHttp.remaining(source.deadline());
            String state = file.path("status").asText();
            if ("completed".equals(state) && file.hasNonNull("result_url")) {
                http.download(base, file.get("result_url").asText(), source.input().staging(), source.deadline());
                return;
            }
            if (terminalFailure(state)) throw new IOException("MinerU 文件解析未完成：" + state);
            if (!List.of("waiting-file", "pending", "running", "completed").contains(state)) {
                throw new IOException("MinerU 返回未知的文件状态");
            }
            if ("waiting-file".equals(state) && !task.uploaded() && file.path("upload").hasNonNull("url")) {
                http.upload(base, source.pdf(), file.get("upload"), source.deadline());
                task = task.afterUpload();
                source.input().remember().accept(task);
            } else {
                TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1), remaining.toNanos()));
            }
            file = status(source, task);
        }
    }

    void await() throws InterruptedException {
        workers.shutdown();
        while (!workers.awaitTermination(1, TimeUnit.DAYS)) {
            // Individual operations enforce their own deadlines.
        }
    }

    @Override public void close() {
        workers.shutdownNow();
        boolean interrupted = false;
        while (!workers.isTerminated()) {
            try {
                workers.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
    private static void run(Source source, RemoteWork work) {
        Exception failure = null;
        try {
            if (Thread.interrupted()) throw new InterruptedException();
            work.run();
            if (Thread.interrupted()) throw new InterruptedException();
            MineruHttp.remaining(source.deadline());
        } catch (IOException | InterruptedException | RuntimeException error) {
            failure = error;
        }
        source.input().completion().accept(failure, source.deadline());
    }

    private static boolean terminalFailure(String status) {
        return List.of("failed", "canceled", "cancelled", "expired").contains(status);
    }

    @FunctionalInterface private interface RemoteWork {
        void run() throws IOException, InterruptedException;
    }
}

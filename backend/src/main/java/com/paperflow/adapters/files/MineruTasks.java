package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.files.MineruSubmission.Source;
import com.paperflow.fulltext.PdfParser;
import com.paperflow.settings.ServiceSettings.MineruConfig;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class MineruTasks implements PdfParser, AutoCloseable {
    private final FileStorage files;
    private final Supplier<MineruConfig> config;
    private final MineruDeployment deployment;
    private final MineruHttp http;
    private final MineruSubmission submissions;
    private final int batchSize;

    public MineruTasks(FileStorage files, ObjectMapper json, Supplier<MineruConfig> config, MineruDeployment deployment,
                       int batchSize, Duration connect, Duration poll, Duration transfer) {
        this.files = files;
        this.config = config;
        this.deployment = deployment;
        this.batchSize = batchSize;
        this.http = new MineruHttp(json, new MineruBundle(files), connect, poll, transfer);
        this.submissions = new MineruSubmission(json, http);
    }

    @Override public Profile profile() {
        return deployment.profile(config.get());
    }

    @Override public void parse(List<Input> inputs) throws InterruptedException {
        if (inputs.isEmpty()) return;
        MineruConfig current;
        Profile expected;
        try {
            current = config.get();
            expected = deployment.profile(current);
        } catch (RuntimeException failure) {
            inputs.forEach(input -> input.completion().accept(failure, 0));
            return;
        }
        var session = new MineruSession(current, inputs.size(), files, http, submissions);
        try {
            var fresh = new ArrayList<Source>();
            for (Input input : inputs) {
                if (Thread.interrupted()) throw new InterruptedException();
                session.prepare(input, expected, fresh);
                if (fresh.size() == batchSize) {
                    session.submit(fresh);
                    fresh.clear();
                }
            }
            if (!fresh.isEmpty()) session.submit(fresh);
            session.await();
        } finally {
            session.close();
        }
    }

    @Override public void close() {
        http.close();
    }

}

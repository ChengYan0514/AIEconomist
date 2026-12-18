package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ParseTask;
import com.paperflow.fulltext.PdfParser.Input;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

final class MineruSubmission {
    private final ObjectMapper json;
    private final MineruHttp http;

    MineruSubmission(ObjectMapper json, MineruHttp http) {
        this.json = json;
        this.http = http;
    }

    Receipt submit(URI base, String tier, List<Source> sources) throws IOException, InterruptedException {
        var manifest = json.createObjectNode();
        var files = manifest.putArray("files");
        for (Source source : sources) {
            files.addObject().put("file_name", source.name()).put("bytes", source.bytes())
                    .put("sha256sum", source.input().staging().originalSha256());
        }
        manifest.putArray("output_formats").add("default");
        manifest.put("ocr_mode", "auto");
        if (!tier.isBlank()) manifest.put("tier", tier);
        long deadline = sources.stream().mapToLong(Source::deadline).max().orElseThrow();
        return new Receipt(http.submit(base, manifest, deadline));
    }

    record Source(Input input, Path pdf, String name, long bytes, long deadline) {}
    record File(ParseTask task, JsonNode status) {}

    static final class Receipt {
        private final String taskId;
        private final HashMap<String, JsonNode> byName = new HashMap<>();
        private final HashSet<String> duplicates = new HashSet<>();
        private final HashSet<String> ids = new HashSet<>();
        private final HashSet<String> duplicateIds = new HashSet<>();

        Receipt(JsonNode response) throws IOException {
            taskId = response.path("task_id").textValue();
            if (taskId == null || !response.path("files").isArray()) throw new IOException("MinerU 创建回执格式无效");
            for (JsonNode file : response.path("files")) {
                String name = file.path("file_name").textValue();
                if (byName.putIfAbsent(name, file) != null) duplicates.add(name);
                String id = file.path("file_id").textValue();
                if (!ids.add(id)) duplicateIds.add(id);
            }
        }

        File file(Source source) throws IOException {
            var file = byName.get(source.name());
            if (file == null || duplicates.contains(source.name())) throw unmatched();
            String id = file.path("file_id").textValue();
            if (id == null || duplicateIds.contains(id)) throw unmatched();
            return new File(new ParseTask(taskId, id, false), file);
        }

        private static IOException unmatched() {
            return new IOException("MinerU 创建回执无法唯一匹配提交的文件");
        }
    }
}

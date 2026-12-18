package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

final class BatchMineru implements AutoCloseable {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    private final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();
    private final Map<String, List<String>> tasks = new ConcurrentHashMap<>();
    private final Map<String, String> hashes = new ConcurrentHashMap<>();
    private final Map<String, String> contents = new ConcurrentHashMap<>();
    private final AtomicInteger next = new AtomicInteger();
    final List<Integer> sizes = new CopyOnWriteArrayList<>();
    final AtomicInteger polls = new AtomicInteger();
    final List<String> polledTasks = new CopyOnWriteArrayList<>();
    volatile boolean rejectPolls;

    BatchMineru() throws IOException {
        server.setExecutor(executor);
        server.createContext("/v1/", this::respond);
        server.start();
    }

    String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] path = exchange.getRequestURI().getPath().split("/");
            String id = path[path.length - 1];
            switch (exchange.getRequestMethod()) {
                case "POST" -> create(exchange);
                case "PUT" -> upload(exchange, id);
                case "GET" -> {
                    if (id.equals("content")) download(exchange, path[path.length - 2]);
                    else if (id.equals("health")) send(exchange, json.writeValueAsBytes(Map.of("status", "ok")));
                    else poll(exchange, id);
                }
                default -> exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    private void create(HttpExchange exchange) throws IOException {
        var files = json.readTree(exchange.getRequestBody()).path("files");
        var response = json.createObjectNode().put("task_id", "batch-" + next.incrementAndGet());
        var receipt = response.putArray("files");
        String task = response.path("task_id").asText();
        var ids = new java.util.ArrayList<String>();
        var names = new java.util.HashSet<String>();
        for (int i = files.size() - 1; i >= 0; i--) {
            String name = files.get(i).path("file_name").asText();
            if (name.isBlank() || !names.add(name)) throw new IOException("Repeated or missing submission name");
            String id = task + "-" + i;
            ids.add(id);
            hashes.put(id, files.get(i).path("sha256sum").asText());
            receipt.addObject().put("file_name", name).put("file_id", id).put("status", "waiting-file")
                    .putObject("upload").put("url", "/v1/uploads/" + id);
        }
        tasks.put(task, ids);
        sizes.add(ids.size());
        send(exchange, json.writeValueAsBytes(response));
    }

    private void poll(HttpExchange exchange, String task) throws IOException {
        polls.incrementAndGet();
        polledTasks.add(task);
        if (rejectPolls) {
            exchange.sendResponseHeaders(503, -1);
            return;
        }
        var response = json.createObjectNode().put("task_id", task);
        var files = response.putArray("files");
        for (String id : tasks.get(task)) {
            String marker = contents.get(id);
            String state = marker == null ? "pending" : switch (marker) {
                case "failed", "cancelled", "expired" -> marker;
                default -> "completed";
            };
            files.addObject().put("file_id", id).put("status", state).put("result_url", "/v1/files/" + id + "/content");
        }
        send(exchange, json.writeValueAsBytes(response));
    }

    private void upload(HttpExchange exchange, String id) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String marker = body.split("\n")[1];
        if (!com.paperflow.fulltext.Sha256.text(body).equals(hashes.get(id)) || marker.equals("upload-error")) {
            exchange.sendResponseHeaders(422, -1);
            return;
        }
        contents.put(id, marker);
        exchange.sendResponseHeaders(200, -1);
    }

    private void download(HttpExchange exchange, String id) throws IOException {
        String marker = contents.get(id);
        if (marker.equals("download-error")) {
            exchange.sendResponseHeaders(500, -1);
            return;
        }
        send(exchange, FixtureZip.zip("structured_content.json", """
                {"pages":[{"page_idx":0,"blocks":[{"type":"text","content":"%s"}]}]}
                """.formatted(marker)));
    }

    private void send(HttpExchange exchange, byte[] bytes) throws IOException {
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}

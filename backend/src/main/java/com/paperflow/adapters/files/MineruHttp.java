package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ParseArtifact;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.time.Duration;

final class MineruHttp implements AutoCloseable {
    private final HttpClient client;
    private final ObjectMapper json;
    private final MineruBundle bundle;
    private final Duration pollTimeout;
    private final Duration transferTimeout;
    private final MineruBodyDeadline bodies = new MineruBodyDeadline();

    MineruHttp(ObjectMapper json, MineruBundle bundle, Duration connect, Duration poll, Duration transfer) {
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(connect).build();
        this.json = json;
        this.bundle = bundle;
        pollTimeout = poll;
        transferTimeout = transfer;
    }

    JsonNode submit(URI base, JsonNode manifest, long deadline) throws IOException, InterruptedException {
        long call = limit(deadline, pollTimeout);
        return readJson(request(base.resolve("v1/tasks"), call).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(manifest))).build(), call);
    }

    JsonNode status(URI base, String task, long deadline) throws IOException, InterruptedException {
        long call = limit(deadline, pollTimeout);
        return readJson(request(base.resolve("v1/tasks/" + task), call).GET().build(), call);
    }

    void upload(URI base, Path pdf, JsonNode upload, long deadline) throws IOException, InterruptedException {
        long call = limit(deadline, transferTimeout);
        var request = request(link(base, upload.path("url").asText()), call);
        var fields = upload.path("headers").fields();
        while (fields.hasNext()) {
            var header = fields.next();
            if (!"content-length".equalsIgnoreCase(header.getKey())) request.header(header.getKey(), header.getValue().asText());
        }
        var response = send(request.PUT(HttpRequest.BodyPublishers.ofFile(pdf)).build());
        bodies.read(response.body(), call, input -> {
            requireSuccess(response.statusCode());
            return null;
        });
    }

    void download(URI base, String path, ParseArtifact staging, long deadline) throws IOException, InterruptedException {
        long call = limit(deadline, transferTimeout);
        var response = send(request(link(base, path), call).GET().build());
        bodies.read(response.body(), call, input -> {
            requireSuccess(response.statusCode());
            bundle.save(staging, input);
            return null;
        });
    }

    private JsonNode readJson(HttpRequest request, long call) throws IOException, InterruptedException {
        var response = send(request);
        return bodies.read(response.body(), call, input -> {
            if (response.statusCode() == 404 && request.method().equals("GET")) return null;
            requireSuccess(response.statusCode());
            byte[] bytes = input.readNBytes(262145);
            if (bytes.length > 262144) throw new IOException("MinerU 状态响应超出大小限制");
            JsonNode parsed = json.readTree(bytes);
            if (parsed == null || !parsed.isObject()) throw new IOException("MinerU 状态响应格式无效");
            return parsed;
        });
    }

    private HttpResponse<java.io.InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    private static URI link(URI base, String value) throws IOException {
        if (value.isBlank()) throw new IOException("MinerU 缺少文件链接");
        URI uri = base.resolve(value);
        if (uri.getUserInfo() != null || uri.getHost() == null || !uri.getScheme().equalsIgnoreCase(base.getScheme())
                || !uri.getHost().equalsIgnoreCase(base.getHost()) || port(uri) != port(base)) {
            throw new IOException("MinerU 返回了不同源的文件链接");
        }
        return uri;
    }

    private static int port(URI address) {
        return address.getPort() >= 0 ? address.getPort() : "https".equalsIgnoreCase(address.getScheme()) ? 443 : 80;
    }

    private static HttpRequest.Builder request(URI uri, long deadline) throws IOException {
        return HttpRequest.newBuilder(uri).timeout(remaining(deadline));
    }

    private static long limit(long deadline, Duration timeout) {
        long now = System.nanoTime();
        return now + Math.min(deadline - now, timeout.toNanos());
    }

    static Duration remaining(long deadline) throws HttpTimeoutException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw new HttpTimeoutException("等待 MinerU 结果超时，可重试以继续查询");
        return Duration.ofNanos(nanos);
    }

    private static void requireSuccess(int status) throws IOException {
        if (status < 200 || status >= 300) throw new IOException("MinerU 请求失败（HTTP " + status + "）");
    }

    @Override public void close() {
        bodies.close();
    }
}

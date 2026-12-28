package org.findme.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 固定 HTTPS 目的地，不跟随重定向，不记录密钥、请求体或原始响应。 */
public final class DeepSeekModel implements CloudModel {
    private static final URI ENDPOINT = URI.create("https://api.deepseek.com/chat/completions");
    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final Gate DESKTOP = new Gate();
    private final Gate gate;
    private volatile String rejected;
    private final String model;
    private final String key;
    private final Transport transport;

    record Response(int status, String body) {}
    @FunctionalInterface interface Transport {
        Response send(HttpRequest request) throws IOException, InterruptedException;
    }

    public DeepSeekModel(String model, String apiKey) {
        this(model, apiKey, DeepSeekModel::send, DESKTOP);
    }

    DeepSeekModel(String model, String apiKey, Transport transport) {
        this(model, apiKey, transport, new Gate());
    }

    private DeepSeekModel(String model, String apiKey, Transport transport, Gate gate) {
        this.gate = gate;
        if (model == null || !model.matches("[a-zA-Z0-9._-]{1,80}")) throw new IllegalArgumentException("模型名称无效");
        if (apiKey == null || !apiKey.matches("[!-~]{1,512}")) throw new IllegalArgumentException("请检查 API Key");
        this.model = model;
        this.key = apiKey;
        this.transport = transport;
    }

    /** 界面只展示本地定义的错误文案，不回显服务端响应或异常中的请求细节。 */
    public static final class Unavailable extends IOException {
        private Unavailable(String message) { super(message); }
    }

    // 搜索、整理和连接测试共用。只在后台等待，取消任务可打断等待。
    private static final class Gate {
        private long next = System.nanoTime();
        private String blocked;

        synchronized void acquire() throws InterruptedException, Unavailable {
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                long now = System.nanoTime();
                long wait = next - now;
                if (wait <= 0) {
                    blocked = null;
                    next = now + TimeUnit.MILLISECONDS.toNanos(500);
                    return;
                }
                if (blocked != null) throw new Unavailable(blocked);
                TimeUnit.NANOSECONDS.timedWait(this, wait);
            }
        }

        synchronized Unavailable pause(String reason, int seconds) {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            if (until - next > 0) {
                blocked = reason;
                next = until;
                notifyAll();
            }
            return new Unavailable(reason);
        }
    }

    @Override public String complete(Task task, String inputJson) throws IOException, InterruptedException {
        if (rejected != null) throw new Unavailable(rejected);
        var payload = Map.of("model", model, "stream", false, "max_tokens", 1024,
                "thinking", Map.of("type", "disabled"), "response_format", Map.of("type", "json_object"),
                "messages", List.of(Map.of("role", "system", "content", task.instruction),
                        Map.of("role", "user", "content", inputJson)));
        var request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key)
                .POST(HttpRequest.BodyPublishers.ofString(CloudAssistant.JSON.writeValueAsString(payload)))
                .build();
        gate.acquire();
        if (rejected != null) throw new Unavailable(rejected);
        Response reply;
        try {
            reply = transport.send(request);
        } catch (java.net.http.HttpTimeoutException e) {
            throw gate.pause("云端请求超时，请稍后重试", 5);
        } catch (IOException e) {
            throw gate.pause("无法连接云端，请检查网络", 5);
        }
        if (reply.status() != 200) {
            if (reply.status() == 429) throw gate.pause("请求频繁，请稍后重试", 15);
            if (reply.status() >= 500) throw gate.pause("云端服务暂不可用", 5);
            if (reply.status() == 401 || reply.status() == 403) {
                rejected = "鉴权失败，请检查密钥并重新保存设置";
                throw new Unavailable(rejected);
            }
            if (reply.status() == 402) throw gate.pause("模型账户余额不足", 15);
            throw new Unavailable("云端请求失败（HTTP " + reply.status() + "）");
        }
        var choice = CloudAssistant.parse(reply.body()).path("choices").path(0);
        var content = choice.path("message").path("content");
        if (!"stop".equals(choice.path("finish_reason").textValue()) || !content.isTextual()
                || content.textValue().isBlank()) throw CloudAssistant.invalid();
        return content.textValue();
    }

    private static final class Client {
        static final HttpClient HTTP = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static Response send(HttpRequest request) throws IOException, InterruptedException {
        var future = Client.HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            var response = future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            return new Response(response.statusCode(), response.body());
        } catch (TimeoutException e) {
            throw new java.net.http.HttpTimeoutException("云端请求超时");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof java.net.http.HttpTimeoutException timeout) throw timeout;
            throw new IOException("连接云端模型失败，请检查网络");
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }
}

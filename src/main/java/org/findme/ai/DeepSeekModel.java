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
    private final String model;
    private final String key;
    private final Transport transport;

    record Response(int status, String body) {}
    @FunctionalInterface interface Transport {
        Response send(HttpRequest request) throws IOException, InterruptedException;
    }

    public DeepSeekModel(String model, String apiKey) {
        this(model, apiKey, DeepSeekModel::send);
    }

    DeepSeekModel(String model, String apiKey, Transport transport) {
        if (model == null || !model.matches("[a-zA-Z0-9._-]{1,80}")) throw new IllegalArgumentException("模型名称无效");
        if (apiKey == null || !apiKey.matches("[!-~]{1,512}")) throw new IllegalArgumentException("请检查 API Key");
        this.model = model;
        this.key = apiKey;
        this.transport = transport;
    }

    @Override public String complete(Task task, String inputJson) throws IOException, InterruptedException {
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
        var reply = transport.send(request);
        if (reply.status() != 200) {
            throw new IOException(switch (reply.status()) {
                case 401, 403 -> "模型鉴权失败，请检查密钥和访问权限";
                case 402 -> "模型账户余额不足";
                case 429 -> "请求过于频繁，请稍后再试";
                default -> "云端请求失败（HTTP " + reply.status() + "）";
            });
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
            throw new IOException("云端请求超时，请稍后再试");
        } catch (ExecutionException e) {
            throw new IOException("连接云端模型失败，请检查网络");
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }
}

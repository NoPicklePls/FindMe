package org.findme.ai;

import org.findme.workspace.FileClassifier.Category;
import org.findme.workspace.FileClassifier.Input;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class CloudAssistantTest {
    @Test void repeatedFailuresDoNotKeepSendingOrExposeSecrets() {
        for (int status : List.of(401,429,503,0)) {
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var model = new DeepSeekModel("deepseek-flash","dummy",request -> {
                calls.incrementAndGet();
                if (status == 0) throw new java.net.http.HttpTimeoutException("dummy");
                return new DeepSeekModel.Response(status,"dummy");
            });
            for (int i=0;i<2;i++) {
                var error = assertThrows(DeepSeekModel.Unavailable.class,
                        () -> model.complete(CloudModel.Task.SEARCH,"{}"));
                assertFalse(error.getMessage().contains("dummy"));
                if (status == 0) assertTrue(error.getMessage().contains("超时"));
            }
            assertEquals(1,calls.get());
        }
    }

    private final CloudAssistant assistant = new CloudAssistant();
    private final Input input = new Input("课设.java", "java", 123, Instant.EPOCH,
            List.of(new Category(7, 0, "代码")));
    private static final String ANSWER = """
            {"action":"SEARCH","fileName":"报告","content":"线程池","extension":"PDF","modifiedWithinDays":14}
            """;

    @Test void noRequestsByDefaultAndSearchDoesNotAuthorizeClassification() throws Exception {
        assertTrue(assistant.classify(input).isEmpty());
        assertThrows(IllegalStateException.class, () -> assistant.suggestSearch("报告"));
        assistant.enable((task, json) -> {
            assertEquals(CloudModel.Task.SEARCH, task);
            assertEquals(Map.of("query", "两周内提到线程池的 PDF 报告"),
                    CloudAssistant.JSON.readValue(json, Map.class));
            return ANSWER;
        }, false);
        assertTrue(assistant.classify(input).isEmpty());
        assertEquals(new CloudAssistant.SearchProposal("报告", "线程池", "pdf", 14),
                assistant.suggestSearch("两周内提到线程池的 PDF 报告").orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> assistant.suggestSearch(" "));
    }

    @Test void metadataOnlyAndNoOutOfScopeAnswers() throws Exception {
        assistant.enable((task, json) -> {
            assertEquals(CloudModel.Task.CLASSIFY, task);
            assertEquals(CloudAssistant.parse("""
                    {"fileName":"课设.java","extension":"java","sizeBytes":123,
                     "lastModifiedTime":"1970-01-01T00:00:00Z","categories":[{"id":7,"parentId":0,"name":"代码"}]}
                    """), CloudAssistant.parse(json));
            return "{\"categoryId\":7}";
        }, true);
        assertEquals(7, assistant.classify(input).orElseThrow().categoryId());
        assertThrows(IllegalArgumentException.class, () -> assistant.classify(
                new Input("D:\\私密\\课设.java", "java", 0, Instant.EPOCH, input.categories())));
        for (String reply : List.of("{\"categoryId\":8}", "{\"categoryId\":\"7\"}",
                "{\"categoryId\":0,\"categoryId\":7}", "{\"categoryId\":7,\"command\":\"open\"}")) {
            assistant.enable((task, json) -> reply, true);
            assertThrows(IOException.class, () -> assistant.classify(input));
        }
    }

    @Test void rejectsUnsupportedCommandsAndInvalidFilters() throws Exception {
        assistant.enable((task, json) -> "{\"action\":\"UNSUPPORTED\"}", false);
        assertTrue(assistant.suggestSearch("帮我打开软件").isEmpty());
        for (String reply : List.of(" ", "not json", ANSWER + "{}", ANSWER.replace("SEARCH", "DELETE"),
                ANSWER.replace("14", "-1"), ANSWER.replace("14", "1.5"), ANSWER.replace("PDF", "../txt"))) {
            assistant.enable((task, json) -> reply, false);
            assertThrows(IOException.class, () -> assistant.suggestSearch("查询"));
        }
    }

    @Test void revocationDiscardsLateResponses() {
        assistant.enable((task, json) -> {
            assistant.disable();
            return "{\"categoryId\":7}";
        }, true);
        assertThrows(CancellationException.class, () -> assistant.classify(input));
    }

    @Test void buildsHttpsRequestAndReadsSimulatedDeepSeekEnvelope() throws Exception {
        assistant.enable(new DeepSeekModel("deepseek-flash", "dummy", request -> {
            assertEquals("https://api.deepseek.com/chat/completions", request.uri().toString());
            assertEquals("Bearer dummy", request.headers().firstValue("Authorization").orElseThrow());
            var body = CloudAssistant.parse(body(request));
            assertEquals("json_object", body.at("/response_format/type").textValue());
            assertEquals("deepseek-flash", body.path("model").textValue());
            assertEquals("报告", CloudAssistant.parse(body.at("/messages/1/content").textValue()).path("query").textValue());
            String reply = CloudAssistant.JSON.writeValueAsString(Map.of("choices", List.of(
                    Map.of("finish_reason", "stop", "message", Map.of("content", ANSWER)))));
            return new DeepSeekModel.Response(200, reply);
        }), false);
        assertEquals(14, assistant.suggestSearch("报告").orElseThrow().modifiedWithinDays());
    }

    private static String body(HttpRequest request) {
        var receiver = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        request.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
                    public void onSubscribe(java.util.concurrent.Flow.Subscription s) { receiver.onSubscribe(s); }
                    public void onNext(java.nio.ByteBuffer b) { receiver.onNext(List.of(b)); }
                    public void onError(Throwable t) { receiver.onError(t); }
                    public void onComplete() { receiver.onComplete(); }
                });
        return receiver.getBody().toCompletableFuture().join();
    }

    @Test void upstreamErrorsDoNotExposeResponseOrKey() {
        for (int status : List.of(200, 401, 429, 503)) {
            assistant.enable(new DeepSeekModel("deepseek-flash", "dummy",
                    request -> new DeepSeekModel.Response(status, "dummy")), true);
            var error = assertThrows(IOException.class, () -> assistant.suggestSearch("报告"));
            assertFalse(error.getMessage().contains("dummy"));
            assertNull(error.getCause());
        }
    }
}

package org.findme.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.findme.workspace.FileClassifier;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/** 一次启用对应一个会话。切换模型或关闭授权后丢弃旧会话返回的结果。 */
public final class CloudAssistant implements FileClassifier {
    public record SearchProposal(String fileName, String content, String extension, int modifiedWithinDays,
                                 String topic, List<String> related, String purpose, List<String> purposeTerms,
                                 List<String> exclude) {
        public SearchProposal(String name, String content, String extension, int days, String topic,
                              List<String> related, String purpose, List<String> purposeTerms) {
            this(name, content, extension, days, topic, related, purpose, purposeTerms, List.of());
        }
        public SearchProposal {
            exclude = List.copyOf(exclude);
            related = List.copyOf(related);
            purposeTerms = List.copyOf(purposeTerms);
        }
        public SearchProposal(String name, String content, String extension, int days) {
            this(name, content, extension, days, "", List.of(), "", List.of());
        }
    }
    private record Session(CloudModel model, boolean allowClassification, boolean review) {}
    private volatile Session session;

    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    public void enable(CloudModel model, boolean allowClassification) {
        enable(model, allowClassification, false);
    }

    public void enable(CloudModel model, boolean allowClassification, boolean review) {
        session = new Session(Objects.requireNonNull(model), allowClassification, review);
    }

    public void disable() { session = null; }

    public boolean enabled() { return session != null; }

    public boolean reviewEnabled() {
        var current = session;
        return current != null && current.review();
    }

    /** 设置中授权后，仅由主动提交触发。 */
    public Optional<SearchProposal> suggestSearch(String confirmedText) throws IOException, InterruptedException {
        var current = session;
        if (current == null) throw new IllegalStateException("尚未启用云端搜索");
        if (confirmedText == null || confirmedText.isBlank() || confirmedText.length() > 1000) {
            throw new IllegalArgumentException("请输入 1 至 1000 个字符的搜索需求");
        }
        var result = request(current, CloudModel.Task.SEARCH, Map.of("query", confirmedText));
        String action = text(result, "action");
        if (action.equals("UNSUPPORTED") && result.size() == 1) return Optional.empty();
        if (!action.equals("SEARCH") || (result.size() != 5 && result.size() != 9 && result.size() != 10)) throw invalid();
        String topic = result.size() >= 9 ? text(result, "topic") : "";
        String purpose = result.size() >= 9 ? text(result, "purpose") : "";
        var related = result.size() >= 9 ? terms(result, "related", 8) : List.<String>of();
        var purposes = result.size() >= 9 ? terms(result, "purposeTerms", 4) : List.<String>of();
        String name = text(result, "fileName");
        String content = text(result, "content");
        String extension = text(result, "extension").toLowerCase(Locale.ROOT);
        if (!extension.matches("[\\p{L}\\p{N}_+-]{0,32}")) throw invalid();
        long days = number(result, "modifiedWithinDays");
        if (days > 36500 || topic.length() > 64 || purpose.length() > 40 ||
                (name.isEmpty() && content.isEmpty() && extension.isEmpty() && days == 0 && topic.isEmpty() && purpose.isEmpty())) {
            throw invalid();
        }
        return Optional.of(new SearchProposal(name, content, extension, (int) days, topic,
                topic.isEmpty() ? List.of() : related, purpose, purpose.isEmpty() ? List.of() : purposes,
                result.size() == 10 ? terms(result, "exclude", 4) : List.of()));
    }

    /** 候选编号只在当前批次有效，模型不能指定文件路径或直接执行操作。 */
    public record Candidate(int id, String name, String folder, String excerpt) {}
    public record Choice(int id, String level, String reason) {}
    public record Review(List<Choice> choices, List<String> more) {}

    public Review review(String query, List<Candidate> candidates, boolean last)
            throws IOException, InterruptedException {
        var current = session;
        if (current == null || !current.review()) throw new IllegalStateException("未授权候选分析");
        if (query.isBlank() || query.length() > 1000 || candidates.size() > 10) throw invalid();
        var ids = new LinkedHashSet<Integer>();
        for (var c : candidates) {
            if (c.id() <= 0 || !ids.add(c.id()) || c.name().length() > 96 || c.folder().length() > 64
                    || c.excerpt().length() > 400 || (c.name() + c.folder()).matches("(?s).*[\\\\/:].*")) throw invalid();
        }
        var reply = request(current, CloudModel.Task.REVIEW,
                Map.of("query", query, "candidates", candidates, "last", last));
        var choices = reply.path("choices");
        if (reply.size() != 2 || !choices.isArray() || choices.size() > candidates.size()) throw invalid();
        var parsed = new java.util.ArrayList<Choice>();
        for (var item : choices) {
            long id = number(item, "id");
            String level = text(item, "level"), reason = text(item, "reason");
            if (item.size() != 3 || id > Integer.MAX_VALUE || !ids.remove((int) id)
                    || !List.of("high", "possible").contains(level) || reason.isBlank() || reason.length() > 64)
                throw invalid();
            parsed.add(new Choice((int) id, level, reason));
        }
        var more = terms(reply, "more", 4);
        if (more.stream().anyMatch(t -> !t.matches("[\\p{L}\\p{N} +.#-]{2,24}"))) throw invalid();
        return new Review(List.copyOf(parsed), last ? List.of() : more);
    }

    static List<String> terms(JsonNode node, String key, int max) throws IOException {
        var terms = node.path(key);
        if (!terms.isArray() || terms.size() > max) throw invalid();
        var unique = new LinkedHashSet<String>();
        for (var term : terms) {
            if (!term.isTextual() || term.textValue().isBlank() || term.textValue().length() > 24
                    || term.textValue().codePoints().anyMatch(Character::isISOControl)) throw invalid();
            unique.add(term.textValue().strip());
        }
        return List.copyOf(unique);
    }

    /** 白名单逐项构造请求。以后本地 Input 增加字段也不会自动发送。 */
    @Override public Optional<Suggestion> classify(Input input) throws IOException, InterruptedException {
        var current = session;
        if (current == null || !current.allowClassification() || input.categories().isEmpty()) return Optional.empty();
        if (input.fileName().matches("(?s).*[\\\\/:].*") || input.extension().matches("(?s).*[\\\\/:].*")) {
            throw new IllegalArgumentException("不能使用文件路径归类");
        }
        var categories = input.categories().stream()
                .map(c -> Map.of("id", c.id(), "parentId", c.parentId(), "name", c.name())).toList();
        var fields = Map.of("fileName", input.fileName(), "extension", input.extension(), "sizeBytes", input.sizeBytes(),
                "lastModifiedTime", input.lastModifiedTime().toString(), "categories", categories);
        var result = request(current, CloudModel.Task.CLASSIFY, fields);
        if (result.size() != 1) throw invalid();
        long id = number(result, "categoryId");
        if (id == 0) return Optional.empty();
        if (input.categories().stream().noneMatch(c -> c.id() == id)) throw invalid();
        return Optional.of(new Suggestion(id, "云端分类建议"));
    }

    private JsonNode request(Session current, CloudModel.Task task, Map<String, ?> fields)
            throws IOException, InterruptedException {
        String input = JSON.writeValueAsString(fields);
        if (input.length() > 32000) throw new IOException("输入过长，请减少候选分类");
        checkSession(current);
        String reply = current.model().complete(task, input);
        checkSession(current);
        return parse(reply);
    }

    private void checkSession(Session expected) {
        if (session != expected || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("本次云端请求已取消");
        }
    }

    static JsonNode parse(String json) throws IOException {
        if (json == null || json.isBlank() || json.length() > 65536) throw invalid();
        try {
            var node = JSON.readTree(json);
            if (node == null || !node.isObject()) throw invalid();
            return node;
        } catch (JsonProcessingException e) {
            throw invalid();
        }
    }

    static String text(JsonNode node, String key) throws IOException {
        var field = node.path(key);
        if (!field.isTextual() || field.textValue().length() > 256
                || field.textValue().codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return field.textValue().strip();
    }

    static long number(JsonNode node, String key) throws IOException {
        var field = node.path(key);
        if (!field.isIntegralNumber() || !field.canConvertToLong() || field.longValue() < 0) throw invalid();
        return field.longValue();
    }

    static IOException invalid() {
        return new IOException("云端返回的格式或条件无效，请重试或使用手动操作");
    }
}

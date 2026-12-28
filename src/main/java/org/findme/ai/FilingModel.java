package org.findme.ai;

import org.findme.workspace.FileClassifier.Category;

import java.io.IOException;
import java.util.*;

import static org.findme.ai.CloudAssistant.*;

/** 独立于搜索授权。这里只接收已筛选的字段，模型无法取得本地文件对象。 */
public final class FilingModel {
    public record Evidence(String name, String extension, long sizeBytes, String modified,
                           String folder, String excerpt) {}
    public record Decision(long categoryId, String level, String reason, List<String> tags) {
        public Decision { tags = List.copyOf(tags); }
    }
    private final CloudModel model;
    private final boolean content;

    public FilingModel(CloudModel model, boolean content) {
        this.model = Objects.requireNonNull(model);
        this.content = content;
    }

    public boolean content() { return content; }

    private com.fasterxml.jackson.databind.JsonNode ask(CloudModel.Task task, Map<String, ?> fields)
            throws IOException, InterruptedException {
        String input = JSON.writeValueAsString(fields);
        if (input.length() > 32000) throw new IOException("分类列表过长，请减少分类数量");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return parse(model.complete(task, input));
    }

    public List<String> outline(String instructions, List<Category> categories, List<String> names)
            throws IOException, InterruptedException {
        if (names.size() > 60 || names.stream().anyMatch(n -> n.contains("/") || n.contains("\\"))) throw invalid();
        var reply = ask(CloudModel.Task.OUTLINE, Map.of("instructions", instructions,
                "categories", categories, "names", names));
        var paths = reply.path("paths");
        if (reply.size() != 1 || !paths.isArray() || paths.isEmpty() || paths.size() > 24) throw invalid();
        var result = new LinkedHashSet<String>();
        for (var p : paths) {
            if (!p.isTextual() || p.asText().length() > 80 || p.asText().isBlank()
                    || p.asText().codePoints().anyMatch(Character::isISOControl)) throw invalid();
            result.add(p.asText().strip());
        }
        return List.copyOf(result);
    }

    public Decision decide(String instructions, List<Category> categories, Evidence file, boolean allowTags)
            throws IOException, InterruptedException {
        if (file.name().matches("(?s).*[\\\\/:].*") || file.folder().matches("(?s).*[\\\\/:].*")
                || file.extension().matches("(?s).*[\\\\/:].*") || file.excerpt().length() > 400
                || !content && (!file.folder().isEmpty() || !file.excerpt().isEmpty())) throw invalid();
        var reply = ask(CloudModel.Task.FILE_INTO, Map.of("instructions", instructions, "categories", categories,
                "file", file, "allowTags", allowTags));
        long id = number(reply, "categoryId");
        String level = text(reply, "level"), reason = text(reply, "reason");
        if (reply.size() != 4 || reason.length() > 100 || reason.isBlank()
                || (id == 0 ? !level.equals("none") : !Set.of("high", "review").contains(level)
                || categories.stream().noneMatch(c -> c.id() == id))) throw invalid();
        String evidence = (file.name() + " " + file.excerpt()).toLowerCase(Locale.ROOT);
        var tags = terms(reply, "tags", 2).stream()
                .filter(t -> allowTags && id != 0 && t.matches("[\\p{L}][\\p{L}0-9+#. -]{1,11}"))
                .filter(t -> !t.matches("(?i).*(待办|待交|已交|完成|进度|重点|紧急|优先|本周|明天|截止|提醒|todo|done|urgent|待处理|进行中).*"))
                .filter(t -> evidence.contains(t.toLowerCase(Locale.ROOT))).toList();
        return new Decision(id, level, reason, tags);
    }
}

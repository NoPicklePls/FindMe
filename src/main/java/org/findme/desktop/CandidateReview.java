package org.findme.desktop;

import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudAssistant.*;
import org.findme.desktop.LibrarySearch.Result;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** 只使用已经通过本地权限、筛选检查的结果。不打开原文件。 */
final class CandidateReview {
    @FunctionalInterface interface Lookup { List<Result> find(SearchProposal next) throws Exception; }
    private CandidateReview() {}

    static List<Result> run(CloudAssistant cloud, String query, SearchProposal plan, List<Result> rows,
                            Lookup lookup, Runnable check, Consumer<String> progress) throws Exception {
        var selected = new LinkedHashMap<Path, Result>();
        var high = new HashSet<Path>();
        var all = new LinkedHashMap<Path, Result>();
        rows.forEach(r -> all.put(r.file().path(), r));
        var batch = rows.stream().limit(10).toList();
        var first = assess(cloud, query, batch, false, selected, high, plan, check, progress);
        if (first.choices().stream().noneMatch(c -> c.level().equals("high"))
                && !first.more().isEmpty() && !plan.topic().isBlank()) {
            var extra = new LinkedHashSet<>(plan.related());
            extra.addAll(first.more());
            extra.remove(plan.topic());
            extra.removeAll(plan.exclude());
            if (!plan.related().containsAll(extra)) {
                check.run();
                progress.accept("正在补查 · " + String.join("、", first.more()));
                var expanded = new SearchProposal(plan.fileName(), plan.content(), plan.extension(),
                        plan.modifiedWithinDays(), plan.topic(), List.copyOf(extra),
                        plan.purpose(), plan.purposeTerms(), plan.exclude());
                var seen = new HashSet<Path>();
                batch.forEach(r -> seen.add(r.file().path()));
                var found = lookup.find(expanded);
                found.forEach(r -> all.put(r.file().path(), r));
                var fresh = found.stream().filter(r -> !seen.contains(r.file().path()) && !r.weak()).limit(5).toList();
                if (!fresh.isEmpty()) assess(cloud, query, fresh, true, selected, high, plan, check, progress);
            }
        }
        check.run();
        var ranked = new ArrayList<>(selected.values());
        ranked.sort(Comparator.comparing(r -> !high.contains(r.file().path())));
        all.forEach((path, r) -> {
            if (!selected.containsKey(path)) ranked.add(new Result(r.file(), r.folder(), r.hits(), r.reason(), true));
        });
        return List.copyOf(ranked);
    }

    private static Review assess(CloudAssistant cloud, String query, List<Result> batch, boolean last,
                                 Map<Path, Result> selected, Set<Path> high, SearchProposal plan,
                                 Runnable check, Consumer<String> progress) throws Exception {
        var candidates = new ArrayList<Candidate>();
        var topics = new ArrayList<>(plan.related());
        if (!plan.topic().isBlank()) topics.add(plan.topic());
        for (var row : batch) candidates.add(describe(candidates.size() + 1, row, topics));
        check.run();
        progress.accept(batch.isEmpty() ? "正在寻找其他线索" :
                (last ? "正在复核 " : "正在分析 ") + batch.size() + " 份候选");
        var review = cloud.review(query, candidates, last);
        check.run();
        for (var choice : review.choices()) {
            var row = batch.get(choice.id() - 1);
            if (choice.level().equals("high")) high.add(row.file().path());
            String prefix = choice.level().equals("high") ? "推荐 · " : "可能相关 · ";
            selected.put(row.file().path(), new Result(row.file(), row.folder(), row.hits(),
                    prefix + choice.reason() + "   ·   " + row.reason()));
        }
        return review;
    }

    static Candidate describe(int id, Result row) {
        return describe(id, row, List.of());
    }

    private static Candidate describe(int id, Result row, List<String> topics) {
        String folder = row.folder();
        int slash = folder.lastIndexOf('/');
        // 不发送来源别名或上层路径。按不同命中段截取上下文，防止长段落挤掉其他线索。
        String leaf = slash < 0 ? "" : folder.substring(slash + 1);
        var parts = new LinkedHashSet<String>();
        var relevant = new ArrayList<org.findme.search.ParagraphHit>();
        for (var hit : row.hits()) {
            String text = hit.text().toLowerCase(Locale.ROOT);
            if (topics.stream().anyMatch(t -> text.contains(t.toLowerCase(Locale.ROOT)))) relevant.add(hit);
            if (relevant.size() == 3) break;
        }
        relevant.addAll(row.hits().stream().limit(5).toList());
        for (var hit : relevant) {
            var text = hit.text();
            String safe = mask(text);
            String lower = safe.toLowerCase(Locale.ROOT);
            int at = Integer.MAX_VALUE;
            for (String word : topics) {
                int index = lower.indexOf(word.toLowerCase(Locale.ROOT));
                if (index >= 0) at = Math.min(at, index);
            }
            if (at == Integer.MAX_VALUE) for (String word : hit.query().split("\\s+")) {
                int index = lower.indexOf(word.toLowerCase(Locale.ROOT));
                if (index >= 0) at = Math.min(at, index);
            }
            int width = row.hits().size() == 1 ? 400 : 130;
            int start = at == Integer.MAX_VALUE ? 0 : Math.max(0, Math.min(at - width / 3, safe.length() - width));
            parts.add(limit(safe.substring(start), width));
            if (parts.size() == 3) break;
        }
        return new Candidate(id, limit(mask(row.file().fileName()), 96), limit(mask(leaf), 64),
                limit(String.join(" … ", parts), 400));
    }

    private static String limit(String s, int size) {
        if (s.length() <= size) return s;
        return s.substring(0, Character.isHighSurrogate(s.charAt(size - 1)) ? size - 1 : size);
    }

    private static String mask(String s) {
        return s.replaceAll("(?i)(?:[a-z]:[\\\\/]|\\\\\\\\|(?<![a-z0-9])/)[^\\r\\n，。；]*", "[路径]")
                .replaceAll("[\\w.+-]{1,128}@[\\w.-]{1,128}", "[邮箱]")
                .replaceAll("(?i)(?:姓名|学生|作者|学号|密码|token|api[_ -]?key)\\s*[:：=]?\\s*[^\\s，。；]+", "[隐私]")
                .replaceAll("(?i)sk-[a-z0-9_-]{8,}", "[密钥]")
                .replaceAll("\\d{6,}[xX]?", "[编号]")
                .replaceAll("(^|[_\\-])\\p{IsHan}{2,4}(?=[_\\-]|\\[编号\\])", "$1[已隐藏]")
                .replaceAll("[\\p{Cntrl}\\\\/:]", " ").strip();
    }
}

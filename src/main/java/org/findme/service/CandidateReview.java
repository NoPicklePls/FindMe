package org.findme.service;

import org.findme.ai.CloudAssistant.*;
import org.findme.ai.CloudAssistant;
import org.findme.service.LibrarySearch.Result;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** 只使用已经通过本地权限、筛选检查的结果。不打开原文件。 */
final class CandidateReview {
    @FunctionalInterface interface Lookup { List<Result> find(SearchProposal next) throws Exception; }
    private CandidateReview() {}

    static List<Result> run(CloudAssistant cloud, String query, SearchProposal plan, List<Result> rows,
                            Lookup lookup, Runnable check, Consumer<String> progress) throws Exception {
        return run(cloud, query, plan, rows, lookup, check, progress, false);
    }

    static List<Result> run(CloudAssistant cloud, String query, SearchProposal plan, List<Result> rows,
                            Lookup lookup, Runnable check, Consumer<String> progress, boolean task) throws Exception {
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
        // 本地证据覆盖全部通过授权和筛选的结果，包括未送审的文件。保留模型同级顺序。
        var matches = new HashMap<Path, SmartSearch.NameMatch>();
        var hidden = new ArrayList<Result>();
        all.forEach((path, r) -> {
            var match = SmartSearch.nameMatch(r.file(), plan);
            if (match != SmartSearch.NameMatch.NONE && (!task || !r.weak())) {
                matches.put(path, match);
                selected.putIfAbsent(path, new Result(r.file(), r.folder(), r.hits(), match.reason));
            } else if (!selected.containsKey(path)) {
                hidden.add(new Result(r.file(), r.folder(), r.hits(), r.reason(), true));
            }
        });
        var ranked = new ArrayList<>(selected.values());
        ranked.sort(Comparator.comparing((Result r) -> matches.getOrDefault(r.file().path(), SmartSearch.NameMatch.NONE))
                .thenComparing(r -> !high.contains(r.file().path())));
        // 找文件保留原有精确标题保护。任务页只把明确推荐和可靠的标题匹配计入推荐。
        if (task) ranked.replaceAll(r -> high.contains(r.file().path()) || matches.containsKey(r.file().path())
                ? r : new Result(r.file(), r.folder(), r.hits(), r.reason(), true));
        ranked.addAll(hidden);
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
        return new Candidate(id, limit(maskName(row.file().fileName()), 96), limit(mask(leaf), 64),
                limit(String.join(" … ", parts), 400));
    }

    private static String limit(String s, int size) {
        if (s.length() <= size) return s;
        return s.substring(0, Character.isHighSurrogate(s.charAt(size - 1)) ? size - 1 : size);
    }

    // 文件名先分离扩展名，再判断独立短字段，避免只遮住下划线左侧的标题。
    private static final java.util.regex.Pattern SHORT_FIELD = java.util.regex.Pattern.compile(
            "(^|[_\\- .()（）【】])([\\p{IsHan}]{2,4})(?=$|[_\\- .()（）【】]|\\[编号\\])");
    private static final Set<String> DOCUMENT_WORDS = Set.of("实习证明", "实习", "证明", "实验报告",
            "报告", "简历", "申请表", "鉴定表", "成绩单", "合同", "证书", "盖章", "扫描件", "签字版");

    static String maskName(String name) {
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String safe = maskFields(stem);
        if (safe.matches(".*[_\\- .()（）【】].*") || safe.contains("[编号]")) {
            safe = SHORT_FIELD.matcher(safe).replaceAll(m -> DOCUMENT_WORDS.contains(m.group(2))
                    ? m.group() : m.group(1) + "[已隐藏]");
        }
        return dot > 0 ? safe + mask(name.substring(dot)) : safe;
    }

    static String mask(String s) {
        return maskFields(s).replaceAll("(^|[_\\-])\\p{IsHan}{2,4}(?=[_\\-]|\\[编号\\])", "$1[已隐藏]");
    }

    private static String maskFields(String s) {
        return s.replaceAll("(?i)(?:[a-z]:[\\\\/]|\\\\\\\\|(?<![a-z0-9])/)[^\\r\\n，。；]*", "[路径]")
                .replaceAll("[\\w.+-]{1,128}@[\\w.-]{1,128}", "[邮箱]")
                .replaceAll("(?<!\\d)(?:\\+?86[ -]?)?1[3-9]\\d[ -]?\\d{4}[ -]?\\d{4}(?!\\d)", "[手机]")
                .replaceAll("(?<!\\d)\\d{6}[ -]?\\d{8}[ -]?\\d{3}[\\dxX](?!\\d)", "[证件]")
                .replaceAll("(?<!\\p{IsHan})\\p{IsHan}{2,4}(?=\\s*同学)", "[姓名]")
                .replaceAll("(?:学号|工号|学生证号)\\s*[:：=]?\\s*[A-Za-z]?\\d(?:[ -]?\\d){4,19}", "[编号]")
                .replaceAll("(?i)bearer\\s+[a-z0-9._~+/=-]+", "[凭据]")
                .replaceAll("(?i)(?:姓名|学生|作者|学号|密码|token|api[_ -]?key)\\s*[:：=]?\\s*[^\\s，。；]+", "[隐私]")
                .replaceAll("(?i)sk-[a-z0-9_-]{8,}", "[密钥]")
                .replaceAll("\\d{6,}[xX]?", "[编号]")
                .replaceAll("[\\p{Cntrl}\\\\/:]", " ").strip();
    }
}

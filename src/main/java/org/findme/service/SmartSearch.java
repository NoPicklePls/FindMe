package org.findme.service;

import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;
import org.findme.service.LibrarySearch.Result;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** 云端只给线索。合并、筛选、排序和推荐理由都在本机完成。 */
final class SmartSearch {
    private SmartSearch() {}

    private static final List<List<String>> ALIASES = List.of(
            List.of("计算机网络", "计网", "TCP", "Wireshark", "VLAN", "抓包", "路由", "UDP", "三次握手", "ARP", "DNS"),
            List.of("操作系统", "进程调度", "死锁", "虚拟内存", "页表"),
            List.of("数据库", "SQL", "MySQL", "关系代数", "事务"),
            List.of("数据结构", "链表", "二叉树", "哈希表", "排序"));
    private static final List<List<String>> USES = List.of(
            List.of("实验报告", "实验", "实验记录"), List.of("复习资料", "复习", "考点", "提纲"),
            List.of("课程设计", "课设"), List.of("课堂笔记", "笔记"));

    // 未配置或等待模型时使用少量本地别名，不推断未指定的格式。
    static SearchProposal local(String text) {
        String topic = text.strip().replaceFirst("^(请)?(帮我|给我|我想)?(找一下|找出|查找|搜索|找)?(我的)?(一份|一下)?", "");
        var exclude = new ArrayList<String>();
        var negative = java.util.regex.Pattern.compile("(?:排除|不要|不含)\\s*([^，。？！,\\s]{1,24})").matcher(topic);
        while (negative.find() && exclude.size() < 4) exclude.add(negative.group(1));
        topic = negative.replaceAll("");
        var date = java.util.regex.Pattern.compile("(?:最近|近|过去)\\s*([一两二三四五六七八九十]|[1-9][0-9]{0,3})\\s*(天|周)").matcher(topic);
        int days = 0;
        if (date.find()) {
            String n = date.group(1).replace('两', '二');
            int count = "一二三四五六七八九十".indexOf(n) + 1;
            days = (count == 0 ? Integer.parseInt(n) : count) * (date.group(2).equals("周") ? 7 : 1);
            if (days > 36500) days = 0;
            topic = date.replaceFirst("");
        }
        var type = java.util.regex.Pattern.compile("(?i)(?<![a-z0-9])(pdf|txt|docx|pptx|xlsx)(?![a-z0-9])").matcher(topic);
        String extension = "";
        if (type.find()) {
            extension = type.group(1).toLowerCase(Locale.ROOT);
            topic = type.replaceFirst("");
        }
        String purpose = "";
        List<String> synonyms = List.of();
        for (var group : USES) {
            if (!topic.contains(group.getFirst())) continue;
            purpose = group.getFirst();
            synonyms = group.subList(1, group.size());
            topic = topic.replace(purpose, "");
            break;
        }
        topic = topic.replaceAll("[，。？！]", "").strip().replaceFirst("^(修改过)?的", "")
                .replaceFirst("的?(文件|文档)?$", "").strip();
        if (topic.isEmpty() && purpose.isEmpty() && days == 0 && extension.isEmpty()) topic = text;
        if (topic.length() > 64) topic = topic.substring(0, 64);
        for (var group : ALIASES) {
            if (group.contains(topic)) return new SearchProposal("", "", extension, days, topic, group, purpose, synonyms, exclude);
        }
        return new SearchProposal("", "", extension, days, topic, List.of(), purpose, synonyms, exclude);
    }

    private record Evidence(int score, String reason) {}
    private record Ranked(Result row, int score, NameMatch match) {}

    /** 只用原始文件名和主检索词判断。目录、正文和扩展词不能触发保留。 */
    enum NameMatch {
        TITLE("文件名匹配完整标题"), BOTH("文件名同时匹配主题和用途"), NONE("");
        final String reason;
        NameMatch(String reason) { this.reason = reason; }
    }

    static NameMatch nameMatch(FileMetadata file, SearchProposal plan) {
        String name = file.fileName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String topic = plan.topic().toLowerCase(Locale.ROOT);
        String purpose = plan.purpose().toLowerCase(Locale.ROOT);
        if (!topic.isBlank() && !purpose.isBlank()) {
            if (stem.contains(topic + purpose)) return NameMatch.TITLE;
            if (stem.contains(topic) && stem.contains(purpose)) return NameMatch.BOTH;
        } else {
            String title = topic.isBlank() ? purpose : topic;
            if (title.isBlank()) title = plan.fileName().toLowerCase(Locale.ROOT);
            if (!title.isBlank() && (stem.contains(title) || name.equals(title))) return NameMatch.TITLE;
        }
        return NameMatch.NONE;
    }

    static List<Result> find(ScanRepository repo, Path demo, Set<Long> online, String location,
                             SearchFilter filter, SearchProposal plan, BooleanSupplier cancelled)
            throws SQLException, IOException {
        var versions = repo.versions();
        Map<Path, String> roots = new HashMap<>();
        Set<Long> selected = new HashSet<>();
        if (demo == null) {
            for (var p : repo.profiles()) {
                if (p.paused() || !online.contains(p.id()) || !location.isEmpty() && !location.equals(p.name())) continue;
                selected.add(p.id());
                roots.put(p.config().root(), p.name());
            }
        } else selected.addAll(versions.keySet());
        var search = new SearchService(repo, selected, cancelled);
        var files = search.byName(plan.fileName(), filter);
        var topics = terms(plan.topic(), plan.related());
        var purposes = terms(plan.purpose(), plan.purposeTerms());
        var words = new LinkedHashSet<>(topics);
        words.addAll(purposes);
        var excluded = new HashSet<FileMetadata>();
        for (var match : search.anyContent(plan.exclude(), filter)) excluded.add(match.file());
        var hits = new HashMap<FileMetadata, List<ParagraphHit>>();
        for (var match : search.anyContent(List.copyOf(words), filter)) hits.put(match.file(), match.hits());
        if (!plan.content().isEmpty()) {
            var required = new HashSet<FileMetadata>();
            for (var match : search.matchingContent(plan.content(), plan.fileName(), filter)) {
                required.add(match.file());
                var merged = new TreeMap<Integer, ParagraphHit>();
                for (var hit : hits.getOrDefault(match.file(), List.of())) merged.put(hit.number(), hit);
                for (var hit : match.hits()) merged.put(hit.number(), hit);
                hits.put(match.file(), List.copyOf(merged.values()));
            }
            files = files.stream().filter(required::contains).toList();
        }
        Map<Path,Set<String>> labels = words.isEmpty() ? Map.of() :
                new WorkspaceStore(repo).searchLabels(files.stream().map(FileMetadata::path).collect(Collectors.toSet()));
        var ranked = new ArrayList<Ranked>();
        // 同目录至少两份其他资料有主题证据才加少量分，不单凭相邻文件召回。
        var neighbors = new HashMap<Path, Integer>();
        var useOnly = new HashSet<Path>();
        for (var file : files) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var paragraphs = hits.getOrDefault(file, List.of());
            Path parent = file.path().getParent();
            String folder;
            String rootName = "";
            if (demo != null) {
                var relative = demo.relativize(parent);
                if (!location.isEmpty() && !relative.startsWith(location)) continue;
                folder = relative.toString().replace('\\', '/');
            } else {
                var root = roots.keySet().stream().filter(parent::startsWith).findFirst().orElseThrow();
                if (root.getFileName() != null) rootName = root.getFileName().toString();
                folder = roots.get(root) + (root.equals(parent) ? "" : "/" + root.relativize(parent).toString().replace('\\', '/'));
            }
            if (!plan.exclude().isEmpty()) {
                String context = (rootName + "/" + folder + "/" + file.fileName()).toLowerCase(Locale.ROOT);
                if (excluded.contains(file) || plan.exclude().stream().anyMatch(t -> context.contains(t.toLowerCase(Locale.ROOT)))) continue;
            }
            var tags = labels.getOrDefault(file.path(), Set.of());
            var texts = words.isEmpty() || paragraphs.isEmpty() ? List.<String>of() :
                    paragraphs.stream().map(p -> p.text().toLowerCase(Locale.ROOT)).toList();
            var theme = evidence(topics, file, rootName + "/" + folder, tags, texts);
            var use = evidence(purposes, file, rootName + "/" + folder, tags, texts);
            if (!words.isEmpty() && theme.score == 0 && use.score == 0) continue;
            if (theme.score > 0) neighbors.merge(parent, 1, Integer::sum);
            else if (use.score > 0) useOnly.add(file.path());
            var reasons = new LinkedHashSet<String>();
            if (theme.score > 0) reasons.add(theme.reason);
            if (use.score > 0) reasons.add(use.reason);
            if (!plan.fileName().isEmpty()) reasons.add("文件名含 " + plan.fileName());
            if (!plan.content().isEmpty()) reasons.add("正文含 " + plan.content());
            if (reasons.isEmpty()) reasons.add("符合筛选条件");
            int score = theme.score * 2 + use.score + (theme.score > 0 && use.score > 0 ? 50 : 0);
            ranked.add(new Ranked(new Result(file, folder, paragraphs, String.join("   ·   ", reasons),
                    !topics.isEmpty() && theme.score == 0), score, nameMatch(file, plan)));
        }
        if (!versions.equals(repo.versions())) throw new CancellationException("来源已改变");
        ranked.replaceAll(item -> {
            var row = item.row();
            var path = row.file().path();
            if (!useOnly.contains(path) || neighbors.getOrDefault(path.getParent(), 0) < 2) return item;
            return new Ranked(new Result(row.file(), row.folder(), row.hits(),
                    row.reason() + "   ·   同目录有相关资料", row.weak()), item.score() + 8, item.match());
        });
        // 稳定排序，同分沿用按修改时间倒序、路径升序的原列表。
        ranked.sort(Comparator.comparing(Ranked::match).thenComparing(item -> item.row().weak())
                .thenComparing(Comparator.comparingInt(Ranked::score).reversed()));
        return ranked.stream().map(Ranked::row).toList();
    }

    private static List<String> terms(String primary, List<String> other) {
        if (primary.isBlank()) return List.of();
        var terms = new LinkedHashSet<String>();
        terms.add(primary);
        terms.addAll(other);
        return List.copyOf(terms);
    }

    private static Evidence evidence(List<String> terms, FileMetadata file, String folder, Set<String> labels,
                                     List<String> hits) {
        int best = 0, channels = 0;
        String reason = "";
        for (String term : terms) {
            int bonus = term.equals(terms.getFirst()) ? 10 : 0;
            String needle = term.toLowerCase(Locale.ROOT);
            if (contains(file.fileName(), needle)) {
                channels |= 1;
                if (best < 32 + bonus) { best = 32 + bonus; reason = "文件名含 " + term; }
            }
            if (contains(folder, needle)) {
                channels |= 2;
                if (best < 30 + bonus) { best = 30 + bonus; reason = "目录含 " + term; }
            }
            for (String label : labels) {
                if (!contains(label.substring(label.indexOf(" · ") + 3), needle)) continue;
                channels |= 4;
                if (best < 34 + bonus) { best = 34 + bonus; reason = label; }
            }
            for (var hit : hits) {
                if (!hit.contains(needle)) continue;
                channels |= 8;
                if (best < 23 + bonus) { best = 23 + bonus; reason = "正文含 " + term; }
                break;
            }
        }
        return new Evidence(best + Math.max(0, Integer.bitCount(channels) - 1) * 6, reason);
    }

    private static boolean contains(String value, String lowerTerm) {
        return value.toLowerCase(Locale.ROOT).contains(lowerTerm);
    }
}

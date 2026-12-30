package org.findme.service;

import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.service.LibrarySearch.Result;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** 任务描述先拆出主题和用途。用途相同但缺少主题证据的资料单独列出。 */
public record TaskIntent(String text, Kind kind) {
    public enum Kind { DEFENSE, STUDY, TEST, GENERAL }

    public static boolean explicit(String input) {
        String text = input.strip();
        if (text.length() > 1000 || text.matches(".*\\.[a-zA-Z0-9]{1,8}$")
                || text.matches("^(测试|复习|开发|研究|设计)(报告|资料|记录|笔记|文档|提纲|计划|方案).*")) return false;
        if (text.matches("^(请)?(帮我|给我|我想|我要)?(查找|找|搜索|搜|打开).*")) return false;
        if (text.matches("^(我|明天|今天|下周|这周).*(要|准备|参加).*(答辩|考试|汇报|演讲).*")) return true;
        return text.matches("^(请)?(帮我|我要|我想要?|我需要|我打算|今天|明天|接下来|现在|开始|继续|再|来|一起|要|想|需要)*(准备|复习|备考|测试|完成|编写|撰写|写|做|开发|整理|制作|修改|优化|调试|研究|开展|进行).+");
    }

    static TaskIntent of(String text) {
        Kind kind = text.matches(".*(答辩|汇报|演讲).*") ? Kind.DEFENSE
                : text.matches(".*(复习|备考|期末|考试).*") ? Kind.STUDY
                : text.matches(".*(测试|调试|性能|优化).*") ? Kind.TEST : Kind.GENERAL;
        return new TaskIntent(text, kind);
    }

    SearchProposal local() {
        var original = SmartSearch.local(text);
        String plain = original.topic().replaceFirst("^(请)?(帮我|给我|我要|我想要?|我需要|我打算|我|今天|明天|接下来|现在|开始|继续|再|来|一起|要|想|需要|参加)*", "")
                .replaceAll("(准备|今天|明天|下周|这周|复习|备考|期末|考试|答辩|汇报|演讲|测试|调试|完成|编写|撰写|写|做|开发|整理|制作|修改|优化|研究|开展|进行|的)", " ")
                .strip();
        String purpose = switch (kind) {
            case DEFENSE -> "答辩";
            case STUDY -> "复习";
            case TEST -> "测试";
            case GENERAL -> original.purpose();
        };
        if (kind == Kind.GENERAL && purpose.isBlank()) {
            for (String use : List.of("作业", "论文", "报告", "项目", "演示稿")) {
                if (!plain.endsWith(use)) continue;
                purpose = use;
                plain = plain.substring(0, plain.length() - use.length()).strip();
                break;
            }
        }
        var use = new LinkedHashSet<>(switch (kind) {
            case DEFENSE -> List.of("演示", "汇报", "项目报告", "问答", "提纲", "源码");
            case STUDY -> List.of("期末", "练习", "错题", "考点", "课件", "笔记", "实验");
            case TEST -> List.of("性能", "对比", "优化", "基准", "test");
            case GENERAL -> original.purposeTerms();
        });
        if (!original.purpose().isEmpty()) use.add(original.purpose());
        if (purpose.equals("作业")) use.addAll(List.of("习题", "实验", "练习"));
        use.addAll(original.purposeTerms());
        var words = new LinkedHashSet<String>();
        // 连写的“java课设”和“Java 课程设计”都保留学科名，不能把“课程设计”当作学科。
        boolean course = plain.contains("课设") || text.contains("课程设计");
        String subject = course ? plain.replace("课设", " ").strip() : plain;
        for (String part : subject.split("\\s+")) {
            if (part.isBlank()) continue;
            words.add(part);
            words.addAll(SmartSearch.local(part).related());
        }
        if (course) {
            words.add("课设");
            words.add("课程设计");
        }
        if (plain.contains("检索性能")) words.add("检索");
        if (plain.contains("代码") || plain.contains("编程")) words.addAll(List.of("源码", "编程", "代码"));
        String topic = words.isEmpty() ? "" : words.removeFirst();
        if (topic.isEmpty() && purpose.isEmpty()) return original;
        return new SearchProposal("", "", original.extension(), original.modifiedWithinDays(), topic,
                List.copyOf(words), purpose, List.copyOf(use), original.exclude());
    }

    /** 通用词只负责扩大候选范围。进入任务推荐还需要具体主题，正文里的零散提及须有用途佐证。 */
    List<Result> prioritize(List<Result> rows, SearchProposal plan) {
        var local = local();
        boolean course = text.contains("课设") || text.contains("课程设计");
        String subject = local.topic().toLowerCase(Locale.ROOT);
        boolean namedCourse = course && !subject.isBlank() && !subject.equals("课设") && !subject.equals("课程设计");
        var terms = new ArrayList<>(plan.related());
        terms.add(plan.topic());
        var normalized = terms.stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();
        String purpose = plan.purpose().toLowerCase(Locale.ROOT);
        var ranked = new ArrayList<Result>();
        for (var row : rows) {
            String location = (row.file().fileName() + " " + row.folder()).toLowerCase(Locale.ROOT);
            boolean reliable = !row.weak();
            if (namedCourse && !plan.topic().isBlank()) {
                boolean direct = location.contains(subject);
                boolean context = courseWord(location) || !local.purpose().isBlank() && location.contains(local.purpose());
                boolean supported = row.hits().stream().anyMatch(hit -> {
                    String line = hit.text().toLowerCase(Locale.ROOT);
                    return (direct || line.contains(subject)) && (context || courseWord(line)
                            || !local.purpose().isBlank() && line.contains(local.purpose()));
                });
                reliable = reliable && (direct && context || supported);
            } else if (reliable && !plan.topic().isBlank() && !plan.purpose().isBlank()) {
                boolean inName = normalized.stream().anyMatch(location::contains);
                if (!inName && !row.hits().isEmpty()) {
                    reliable = location.contains(purpose) || row.hits().stream().anyMatch(hit -> {
                        String line = hit.text().toLowerCase(Locale.ROOT);
                        return line.contains(purpose) && normalized.stream().anyMatch(line::contains);
                    });
                }
            }
            ranked.add(reliable || row.weak() ? row : new Result(row.file(), row.folder(), row.hits(), row.reason(), true));
        }
        return List.copyOf(ranked);
    }

    private static boolean courseWord(String text) {
        return text.contains("课设") || text.contains("课程设计");
    }

    String group(Result row) {
        if (row.weak()) return "其他可能相关";
        var name = row.file().fileName().toLowerCase(Locale.ROOT);
        boolean code = name.matches(".*\\.(java|py|js|ts|cpp|c|zip|jar|exe|sql|kt)$");
        return switch (kind) {
            case DEFENSE -> code || name.matches(".*(源码|测试|性能|演示程序).*") ? "项目演示"
                    : name.matches(".*(要求|通知|安排|顺序|参考|时间).*") ? "参考资料" : "答辩材料";
            case STUDY -> name.matches(".*(练习|试卷|题|作业).*") ? "练习与错题"
                    : code || name.matches(".*(实验|抓包).*") ? "实验回顾" : "课程重点";
            case TEST -> code || name.contains("测试用例") ? "代码与测试" : "对比材料";
            case GENERAL -> code ? "项目文件" : name.matches(".*\\.(pdf|pptx?|docx?|md|txt)$") ? "文档与资料" : "其他文件";
        };
    }
}

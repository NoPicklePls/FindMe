package org.findme.service;

import org.findme.model.FileMetadata;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskIntentTest {
    @Test void distinguishesLookingForOneFileFromPreparingATask() {
        assertFalse(TaskIntent.explicit("帮我找我的实习证明"));
        assertFalse(TaskIntent.explicit("找一份计算机网络实验报告"));
        assertFalse(TaskIntent.explicit("Java课设答辩.pptx"));
        assertFalse(TaskIntent.explicit("测试报告"));
        assertTrue(TaskIntent.explicit("我明天要参加课程答辩"));
        assertEquals("作业", TaskIntent.of("我想写代码作业").local().purpose());
        for (String phrase : List.of("我要准备明天的 Java 课设答辩", "我要复习计算机网络期末考试", "我要测试 FindMe 的检索性能")) {
            assertTrue(TaskIntent.explicit(phrase));
        }
        var study = TaskIntent.of("我要复习计算机网络期末考试").local();
        assertEquals("计算机网络", study.topic());
        assertTrue(study.related().contains("TCP"));
        var defense = TaskIntent.of("我要准备明天的 Java 课设答辩").local();
        assertEquals("Java", defense.topic());
        assertEquals("答辩", defense.purpose());
        assertTrue(defense.related().contains("课程设计"));
        var plan = TaskIntent.of("我要测试 FindMe 的检索性能，排除旧稿").local();
        assertEquals("FindMe", plan.topic());
        assertTrue(plan.related().contains("检索"));
        assertEquals(List.of("旧稿"), plan.exclude());
    }

    @Test void genericPresentationWordsAloneDoNotEstablishTheCourse() {
        var task = TaskIntent.of("我要准备java课设答辩");
        assertEquals("java", task.local().topic());
        var report = file(Path.of("生涯发展报告.pdf"));
        var hit = new org.findme.search.ParagraphHit(report, 1, "在课程设计中练习了演示技巧", "课程设计");
        var incidental = new LibrarySearch.Result(report, "个人资料", List.of(hit), "正文含 课程设计");
        var notice = new LibrarySearch.Result(file(Path.of("答辩通知.txt")), "资料/Java课设", List.of());
        var other = new LibrarySearch.Result(file(Path.of("答辩安排.txt")), "资料/Python课设", List.of());
        var rows = task.prioritize(List.of(incidental, notice, other), task.local());
        assertEquals(List.of(true, false, true), rows.stream().map(LibrarySearch.Result::weak).toList());
    }

    @Test void folderSelectionKeepsSameNamesAndOnlyIncludesFilteredDescendants() {
        var root = Path.of("课设").toAbsolutePath();
        var a = file(root.resolve("甲/报告.txt"));
        var b = file(root.resolve("乙/子目录/报告.txt"));
        var c = file(root.resolve("乙/参考资料.md"));
        var files = List.of(a, b, c);
        var rows = WorkspaceSelection.rows(files, "报告", true, root, List.of(root));
        assertEquals(2, rows.size());
        var selection = new WorkspaceSelection();
        for (var row : rows) selection.select(row.files(), true);
        assertEquals(2, selection.size());
        selection.select(List.of(a, c), true);
        assertEquals(3, selection.size());
        assertEquals(1, selection.reconcile(List.of(a, c)));
        assertEquals(List.of(a, c), selection.files());
        assertEquals(1, WorkspaceSelection.rows(files, "乙 报告", false, null, List.of(root)).size());
    }

    private static FileMetadata file(Path path) {
        return FileMetadata.of(path.toAbsolutePath(), 5, Instant.EPOCH, Instant.EPOCH);
    }
}

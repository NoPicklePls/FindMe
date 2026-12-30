package org.findme.service;

import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudModel;
import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.findme.service.LibrarySearch.Result;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class CandidateReviewTest {
    @Test void masksFormattedPersonalFieldsWithoutRemovingCourseTerms() {
        String masked = CandidateReview.mask("张三 同学，学号 A2025 1234，+86 138-1234-5678，"
                + "123456 20000101 123X，Bearer example.token，TCP 实验");
        for (String secret : List.of("张三","2025","138","1234","5678","20000101","123X","example"))
            assertFalse(masked.contains(secret));
        assertTrue(masked.contains("TCP 实验"));
    }

    private static final CloudAssistant.SearchProposal CERTIFICATE = new CloudAssistant.SearchProposal(
            "", "", "", 0, "实习", List.of(), "证明", List.of());

    @Test void protectsNamedCopiesEvenWhenCloudPrefersAssessmentForm() throws Exception {
        var ai = new CloudAssistant();
        ai.enable((task, json) -> {
            assertTrue(json.contains("实习证明_[已隐藏].pdf"), json);
            assertFalse(json.contains("张三"));
            return """
                    {"choices":[{"id":1,"level":"high","reason":"证明原件"},
                                {"id":2,"level":"possible","reason":"鉴定材料"}],"more":[]}
                    """;
        }, false, true);
        var rows = CandidateReview.run(ai, "帮我找我的实习证明", CERTIFICATE, List.of(
                row("实习证明.docx", "实习证明"), row("实习生鉴定表.docx", "实习"),
                row("实习证明_张三.pdf", ""), row("实习_盖章_证明.jpg", ""),
                row("信件.txt", "实习证明")), p -> fail(), () -> {}, s -> {});
        assertEquals(List.of("实习证明.docx", "实习证明_张三.pdf", "实习_盖章_证明.jpg", "实习生鉴定表.docx"),
                rows.stream().filter(r -> !r.weak()).map(r -> r.file().fileName()).toList());
        assertTrue(rows.get(1).reason().contains("文件名"));
        assertTrue(rows.getLast().weak());
    }

    @Test void protectsMatchesOutsideReviewBudgetWithoutAnotherRequest() throws Exception {
        var ai = new CloudAssistant();
        var calls = new AtomicInteger();
        ai.enable((task, json) -> {
            calls.incrementAndGet();
            assertFalse(json.contains("第十一份"));
            return "{\"choices\":[],\"more\":[]}";
        }, false, true);
        var files = new java.util.ArrayList<>(IntStream.range(0, 10)
                .mapToObj(i -> row("实习日记" + i + ".txt", "证明")).toList());
        files.add(row("第十一份实习证明.pdf", ""));
        var found = CandidateReview.run(ai, "实习证明", CERTIFICATE, files, p -> fail(), () -> {}, s -> {});
        assertEquals(1, calls.get());
        assertFalse(found.getFirst().weak());
        assertEquals("第十一份实习证明.pdf", found.getFirst().file().fileName());
        assertEquals(10, found.stream().filter(Result::weak).count());
    }

    @Test void redactsBothNamePositionsButKeepsDocumentTitle() {
        for (String name : List.of("张三_实习证明.pdf", "实习证明-张三.docx", "实习证明（张三）.pdf",
                "实习证明_张三_2025000011.pdf")) {
            var safe = CandidateReview.describe(1, row(name, "")).name();
            assertTrue(safe.contains("实习证明"), safe);
            assertFalse(safe.contains("张三"), safe);
            assertFalse(safe.contains("2025000011"), safe);
        }
    }

    private static Result row(String name, String text) {
        var f = FileMetadata.of(Path.of(name), 1, Instant.EPOCH, Instant.EPOCH);
        return new Result(f, "私人路径/课程/计网", text.isEmpty() ? List.of() :
                List.of(new ParagraphHit(f, 1, text, "TCP")));
    }

    @Test void separateConsentAndRedaction() throws Exception {
        var assistant = new CloudAssistant();
        var sample = CandidateReview.describe(1, row("网安2511_张三_2025000011.docx",
                "TCP 姓名：李四，邮箱 abc@test.cn 学号 2025000011 C:\\Users\\Private\\x.txt"));
        var fields = sample.toString();
        for (String secret : List.of("张三", "李四", "2025000011", "私人路径", "Private", "abc@test.cn"))
            assertFalse(fields.contains(secret), secret);
        assertTrue(fields.contains("TCP"));
        assertEquals("", CandidateReview.describe(1, row("a", "")).excerpt());
        assertEquals(400, CandidateReview.describe(1, row("b", "TCP".repeat(500))).excerpt().length());
        assistant.enable((task, json) -> fail(), true);
        assertThrows(IllegalStateException.class, () -> assistant.review("计网", List.of(sample), false));
    }

    @Test void boundedRetryPreservesRestrictionsAndPromotesNewEvidence() throws Exception {
        var assistant = new CloudAssistant();
        var calls = new AtomicInteger();
        assistant.enable((task, json) -> {
            assertEquals(CloudModel.Task.REVIEW, task);
            int n = calls.incrementAndGet();
            assertEquals(n == 1 ? 10 : 5, json.split("\"excerpt\"").length - 1);
            return n == 1 ? "{\"choices\":[],\"more\":[\"DHCP\"]}" :
                    "{\"choices\":[{\"id\":2,\"level\":\"high\",\"reason\":\"有 DHCP 实验记录\"}],\"more\":[\"UDP\"]}";
        }, false, true);
        var plan = SmartSearch.local("找一份计算机网络实验报告 PDF，排除Java");
        assertEquals(List.of("Java"), plan.exclude());
        assertEquals("计算机网络", plan.topic());
        var rows = IntStream.range(1, 18).mapToObj(i -> row("实验"+i+".pdf", "实验")).toList();
        var found = CandidateReview.run(assistant, "计网", plan, rows.subList(0, 10), p -> {
            assertEquals("pdf", p.extension());
            assertEquals(plan.exclude(), p.exclude());
            return rows;
        }, () -> {}, msg -> {});
        assertEquals(2, calls.get());
        assertEquals("实验12.pdf", found.getFirst().file().fileName());
        assertEquals(16, found.stream().filter(Result::weak).count());
    }

    @Test void rejectsUnknownIdsAndDuplicateSelections() {
        var ai = new CloudAssistant();
        var batch = List.of(CandidateReview.describe(1, row("test", "TCP")));
        String choice = "{\"id\":1,\"level\":\"high\",\"reason\":\"TCP\"}";
        for (var invalid : List.of(choice.replace("1","9"), choice + "," + choice)) {
            ai.enable((task, json) -> "{\"choices\":[" + invalid + "],\"more\":[]}", false, true);
            assertThrows(IOException.class, () -> ai.review("计网", batch, false));
        }
    }

    @Test void strongMatchStopsImmediately() throws Exception {
        var ai = new CloudAssistant();
        ai.enable((task, json) -> "{\"choices\":[{\"id\":1,\"level\":\"high\",\"reason\":\"TCP\"}],\"more\":[\"DHCP\"]}", false, true);
        var rows = CandidateReview.run(ai, "计网", SmartSearch.local("计网"),
                List.of(row("记录", "TCP"), row("Java实验报告", "实验")), p -> fail(), () -> {}, msg -> {});
        assertFalse(rows.getFirst().weak());
        assertTrue(rows.getLast().weak());
    }
}

package org.findme.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchDemoTest {
    @Test
    void distinguishesTwoVersionsWithoutExposingMetadataOnlyContent() throws Exception {
        assertEquals("""
                {"status":"ok","byName":3,"indexed":2,"hits":[{"path":"定稿/实验报告.txt","number":2,"html":"<mark>线程池</mark>复用了工作线程，减少了创建开销。"},{"path":"初稿/实验报告.txt","number":1,"html":"计划比较<mark>线程池</mark>和手动创建线程的开销。"}]}""",
                SearchDemo.run("线程池"));
    }

    @Test
    void usesTheSuppliedWordsOnlyAsLiteralQueryText() throws Exception {
        String json = SearchDemo.run("线程池 复用");
        assertTrue(json.contains("<mark>线程池复用</mark>"));
        assertFalse(json.contains("初稿"));
        assertEquals("{\"status\":\"ok\",\"byName\":3,\"indexed\":2,\"hits\":[]}", SearchDemo.run("仅授权"));
    }
}

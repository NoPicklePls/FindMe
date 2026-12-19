package org.findme.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseCheckTest {
    // 每个测试都有自己的临时目录，不修改项目运行时生成的自检库。
    @TempDir
    Path tempDir;

    @Test
    void firstRunCreatesSampleInNewDirectory() throws Exception {
        Path file = tempDir.resolve("测试 数据").resolve("self-check.db");

        assertEquals(DatabaseCheck.Result.CREATED, DatabaseCheck.check(file));
        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void reopeningVerifiesTheSameRowWithoutAddingAnother() throws Exception {
        Path file = tempDir.resolve("self-check.db");
        DatabaseCheck.check(file);

        assertEquals(DatabaseCheck.Result.VERIFIED, DatabaseCheck.check(file));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM self_check")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
    }

    @Test
    void changedSampleIsReportedAndPreserved() throws Exception {
        Path file = tempDir.resolve("self-check.db");
        DatabaseCheck.check(file);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE self_check SET message = '被修改的样例' WHERE id = 1");

            assertThrows(SQLException.class, () -> DatabaseCheck.check(file));
            try (var rows = statement.executeQuery("SELECT message FROM self_check WHERE id = 1")) {
                assertTrue(rows.next());
                assertEquals("被修改的样例", rows.getString(1));
            }
        }
    }

    @Test
    void existingFileCannotBeUsedAsDirectory() throws IOException {
        Path occupied = Files.writeString(tempDir.resolve("data"), "原有内容");

        assertThrows(IOException.class, () -> DatabaseCheck.check(occupied.resolve("self-check.db")));
        assertEquals("原有内容", Files.readString(occupied));
    }
}

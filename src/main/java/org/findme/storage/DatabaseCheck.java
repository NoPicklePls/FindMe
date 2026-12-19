package org.findme.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** 只检查独立的自检库，不读取用户文档。 */
public final class DatabaseCheck {
    public enum Result { CREATED, VERIFIED }

    private static final String SAMPLE = "FindMe 自检样例";

    private DatabaseCheck() {
    }

    /** 返回本次是新建了样例，还是核对了已有样例。旧值不符时抛出异常并保留原值。 */
    public static Result check(Path database) throws IOException, SQLException {
        Path file = database.toAbsolutePath();
        Files.createDirectories(file.getParent());

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS self_check (
                        id INTEGER PRIMARY KEY,
                        message TEXT NOT NULL
                    )
                    """);

            // 固定用编号 1。已有记录时不能覆盖，否则无法发现数据被改动。
            int inserted;
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO self_check (id, message) VALUES (1, ?)
                    ON CONFLICT(id) DO NOTHING
                    """)) {
                insert.setString(1, SAMPLE);
                inserted = insert.executeUpdate();
            }

            try (ResultSet rows = statement.executeQuery("SELECT message FROM self_check WHERE id = 1")) {
                if (!rows.next() || !SAMPLE.equals(rows.getString("message"))) {
                    throw new SQLException("自检样例缺失或内容不匹配");
                }
            }
            return inserted == 1 ? Result.CREATED : Result.VERIFIED;
        }
    }
}

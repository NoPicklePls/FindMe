package org.findme.cli;

import org.findme.storage.DatabaseCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;

public final class FindMe {
    private static final Logger LOG = LoggerFactory.getLogger(FindMe.class);
    private static final Path CHECK_DB = Path.of("data", "self-check.db");

    public static void main(String[] args) {
        if (args.length != 1 || !"check".equals(args[0])) {
            LOG.warn("命令格式错误，期望一个 check 参数");
            System.out.println("{\"error\":\"usage: java -jar target/findme.jar check\"}");
            System.exit(2);
        }

        try {
            DatabaseCheck.Result result = DatabaseCheck.check(CHECK_DB);
            LOG.info("数据库自检通过，样例状态为 {}", result);
            System.out.println("{\"status\":\"ok\",\"sample\":\"" + result + "\"}");
        } catch (IOException | SQLException e) {
            LOG.error("数据库自检失败，请检查 {}", CHECK_DB, e);
            System.out.println("{\"error\":\"check_failed\",\"log\":\"logs/findme.log\"}");
            System.exit(1);
        }
    }
}

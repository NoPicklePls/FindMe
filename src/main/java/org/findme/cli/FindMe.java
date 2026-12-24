package org.findme.cli;

import org.findme.storage.DatabaseCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.ExecutionException;

public final class FindMe {
    private static final Logger LOG = LoggerFactory.getLogger(FindMe.class);
    private static final Path CHECK_DB = Path.of("data", "self-check.db");

    public static void main(String[] args) {
        if (args.length != 1 || !("check".equals(args[0]) || "scan-demo".equals(args[0]))) {
            LOG.warn("命令格式错误，期望 check 或 scan-demo");
            System.out.println("{\"error\":\"usage: java -jar target/findme.jar check|scan-demo\"}");
            System.exit(2);
        }

        try {
            if ("scan-demo".equals(args[0])) {
                String summary = ScanDemo.run();
                LOG.info("临时目录扫描与撤销验证通过 {}", summary);
                System.out.println(summary);
                return;
            }
            DatabaseCheck.Result result = DatabaseCheck.check(CHECK_DB);
            LOG.info("数据库自检通过，样例状态为 {}", result);
            System.out.println("{\"status\":\"ok\",\"sample\":\"" + result + "\"}");
        } catch (IOException | SQLException | ExecutionException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            LOG.error("运行 {} 失败", args[0], e);
            String error = "check".equals(args[0]) ? "check_failed" : "scan_demo_failed";
            System.out.println("{\"error\":\"" + error + "\",\"log\":\"logs/findme.log\"}");
            System.exit(1);
        }
    }
}

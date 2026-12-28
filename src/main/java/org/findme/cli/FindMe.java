package org.findme.cli;

import org.findme.desktop.FindMeDesktop;
import org.findme.storage.DatabaseCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ExecutionException;

public final class FindMe {
    static {
        System.setProperty("findme.logs", org.findme.AppPaths.HOME.resolve("logs").toString());
    }

    private static final Logger LOG = LoggerFactory.getLogger(FindMe.class);
    private static final java.util.logging.Logger VECTOR_LOG =
            java.util.logging.Logger.getLogger("org.apache.lucene.internal.vectorization.VectorizationProvider");
    private static final Path CHECK_DB = org.findme.AppPaths.HOME.resolve("data/self-check.db");

    public static void main(String[] args) {
        if (args.length == 0 || (args.length == 1 && "desktop".equals(args[0]))) {
            VECTOR_LOG.setLevel(java.util.logging.Level.SEVERE);
            FindMeDesktop.launchDesktop();
            return;
        }
        if (LibraryCli.COMMANDS.contains(args[0])) {
            VECTOR_LOG.setLevel(java.util.logging.Level.SEVERE);
            var result = LibraryCli.run(org.findme.AppPaths.LIBRARY.resolve("index.db"), args);
            System.out.writeBytes((result.json() + "\n").getBytes(StandardCharsets.UTF_8));
            System.exit(result.code());
            return;
        }
        boolean searchDemo = args.length <= 2 && "search-demo".equals(args[0]);
        boolean single = args.length == 1 && Set.of("check", "scan-demo", "organize-demo").contains(args[0]);
        if (!searchDemo && !single) {
            LOG.warn("命令格式错误，期望 desktop、check、scan-demo、organize-demo 或 search-demo");
            System.out.println("{\"error\":\"usage: java -jar target/findme.jar desktop|check|scan-demo|organize-demo|search-demo [keywords]|search <keywords>|detail <absolute-path>|workspaces|workspace <id>\"}");
            System.exit(2);
        }

        try {
            if (searchDemo) {
                String query = args.length == 2 ? args[1] : "线程池";
                if (query.codePointCount(0, query.length()) > 256) {
                    System.out.println("{\"error\":\"query_too_long\",\"max\":256}");
                    System.exit(2);
                }
                // 本演示使用普通 CPU 搜索，省略 Lucene 对可选向量模块的性能提示。
                VECTOR_LOG.setLevel(java.util.logging.Level.SEVERE);
                String summary = SearchDemo.run(query);
                LOG.info("临时文档离线检索演示完成");
                if (System.console() == null) {
                    System.out.writeBytes((summary + "\n").getBytes(StandardCharsets.UTF_8));
                } else {
                    System.out.println(summary);
                }
                return;
            }
            if ("scan-demo".equals(args[0])) {
                String summary = ScanDemo.run();
                LOG.info("临时目录扫描与撤销验证通过 {}", summary);
                System.out.println(summary);
                return;
            }
            if ("organize-demo".equals(args[0])) {
                String summary = OrganizeDemo.run();
                LOG.info("副本、相似版本与工作区验证通过 {}", summary);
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
            String error = args[0].replace('-', '_') + "_failed";
            System.out.println("{\"error\":\"" + error + "\",\"log\":\"logs/findme.log\"}");
            System.exit(1);
        }
    }
}

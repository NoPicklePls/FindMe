package org.findme;

import java.nio.file.Path;

/** 安装版和它的命令行共用用户目录，JAR 延续原工作目录。 */
public final class AppPaths {
    private AppPaths() {}

    public static final Path HOME = Boolean.getBoolean("findme.installed")
            ? Path.of(System.getenv("LOCALAPPDATA"), "FindMeData") : Path.of("");
    public static final Path LIBRARY = HOME.resolve("data/library");
}

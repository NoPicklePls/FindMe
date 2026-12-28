package org.findme.desktop;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;
import java.util.UUID;

/** 文件中只写入固定的偏好字段。凭据按本地库目录隔离。 */
final class AiPreferences {
    record Options(String model, boolean remember, boolean permissions, boolean search,
                   boolean review, boolean filing, boolean content) {}
    private final Path file;
    private final WindowsCredential credential;

    AiPreferences(Path file) {
        this.file = file.toAbsolutePath().normalize();
        credential = new WindowsCredential(UUID.nameUUIDFromBytes(
                this.file.toString().getBytes(StandardCharsets.UTF_8)).toString());
    }

    Options load() throws IOException {
        var p = new Properties();
        if (Files.exists(file)) try (var in = Files.newBufferedReader(file)) { p.load(in); }
        boolean permissions = flag(p,"rememberPermissions");
        boolean search = flag(p,"search");
        boolean filing = permissions && flag(p,"filing");
        String model = "deepseek-v4-pro".equals(p.getProperty("model")) ? "deepseek-v4-pro" : "deepseek-flash";
        return new Options(model,flag(p,"rememberKey"),permissions,search,
                search && permissions && flag(p,"review"),filing,filing && flag(p,"content"));
    }

    private static boolean flag(Properties p, String key) { return Boolean.parseBoolean(p.getProperty(key)); }
    String key() throws IOException { return credential.read(); }

    void save(Options o, String key, boolean previouslySaved) throws IOException {
        var p = new Properties();
        p.setProperty("model",o.model());
        p.setProperty("rememberKey",Boolean.toString(o.remember()));
        p.setProperty("rememberPermissions",Boolean.toString(o.permissions()));
        p.setProperty("search",Boolean.toString(o.search()));
        p.setProperty("review",Boolean.toString(o.permissions() && o.review()));
        p.setProperty("filing",Boolean.toString(o.permissions() && o.filing()));
        p.setProperty("content",Boolean.toString(o.permissions() && o.content()));
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(),"findme-ai-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(tmp)) { p.store(out, "FindMe AI"); }
            if (o.remember() && !key.isBlank()) credential.write(key);
            else if (!o.remember() && previouslySaved) credential.delete();
            Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}

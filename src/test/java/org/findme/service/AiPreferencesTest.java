package org.findme.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AiPreferencesTest {
    @TempDir Path directory;

    @Test void migrateOnlyExplicitlyRememberedPermissions() throws Exception {
        var file = directory.resolve("ai.properties");
        var prefs = new AiPreferences(file);
        assertFalse(prefs.load().enabled());
        String old = "model=deepseek-v4-pro\nsearch=true\nreview=true\nfiling=true\ncontent=true\n";
        Files.writeString(file, old);
        var limited = prefs.load();
        assertTrue(limited.enabled() && limited.search());
        assertFalse(limited.filing() || limited.review() || limited.content());
        Files.writeString(file, old + "rememberPermissions=true\n");
        var o = prefs.load();
        assertTrue(o.review() && o.filing() && o.content());
        assertEquals("deepseek-v4-pro", o.model());
    }

    @Test void masterPauseRetainsChoicesButRevokingFeaturesClearsGrants() throws Exception {
        var file = directory.resolve("ai.properties");
        var prefs = new AiPreferences(file);
        var on = prefs.load().power(true).search(true, true).filing(true, true);
        prefs.save(on.power(false), "synthetic-key", false);
        assertFalse(prefs.load().enabled());
        assertEquals(on, prefs.load().power(true));
        assertFalse(Files.readString(file).contains("synthetic-key"));
        var off = on.search(false, true).filing(false, true);
        prefs.save(off, "", false);
        assertFalse(prefs.load().review() || prefs.load().content());
        assertEquals(off, prefs.load());
    }
}

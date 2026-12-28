package org.findme.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CloseBehaviorTest {
    @TempDir
    Path directory;

    @Test
    void defaultsToExitAndPersistsExplicitChoices() throws Exception {
        var file = directory.resolve("偏好/desktop.properties");
        assertFalse(CloseBehavior.readSetting(file));
        assertTrue(Files.notExists(file));
        CloseBehavior.saveSetting(file, true);
        assertTrue(CloseBehavior.readSetting(file));
        CloseBehavior.saveSetting(file, false);
        assertFalse(CloseBehavior.readSetting(file));
    }

    @Test
    void wallpaperAndTrayPreserveEachOther() throws Exception {
        var file = directory.resolve("设置/settings.properties");
        CloseBehavior.saveSetting(file, true);
        CloseBehavior.saveProperty(file, "wallpaper", "LOCAL");
        assertTrue(CloseBehavior.readSetting(file));
        CloseBehavior.saveSetting(file, false);
        assertEquals("LOCAL", CloseBehavior.load(file).getProperty("wallpaper"));
    }

    @Test
    void invalidChoiceCannotEnableTrayAndOtherSettingsSurvive() throws Exception {
        var file = directory.resolve("desktop.properties");
        Files.writeString(file, "keepRunning=unknown\ntheme=山湖\n");
        assertFalse(CloseBehavior.readSetting(file));
        CloseBehavior.saveSetting(file, true);
        assertTrue(Files.readString(file).contains("theme=山湖"));

        var invalid = "other=\\uZZZZ\n";
        Files.writeString(file, invalid);
        assertThrows(IOException.class, () -> CloseBehavior.saveSetting(file, false));
        assertEquals(invalid, Files.readString(file));
    }
}

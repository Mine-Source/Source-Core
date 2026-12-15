package dev.sourcecore.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SettingTest {

    @Test
    void booleanCoercionAcceptsOnlyExplicitBooleanValues() {
        Setting setting = Setting.bool("enabled", "general", "config.yml", "enabled");

        assertEquals(Boolean.TRUE, setting.coerce(true));
        assertEquals(Boolean.FALSE, setting.coerce("false"));
        assertEquals(Boolean.TRUE, setting.coerce("TRUE"));
        assertNull(setting.coerce("yes"));
        assertNull(setting.coerce(1));
        assertNull(setting.coerce(null));
    }

    @Test
    void integerCoercionRejectsFractionsAndOutOfRangeValues() {
        Setting setting = Setting.integer("limit", "general", "config.yml", "limit", 1, 100, 1);

        assertEquals(25, setting.coerce(25));
        assertEquals(25, setting.coerce("25"));
        assertNull(setting.coerce(25.5));
        assertNull(setting.coerce("25.5"));
        assertNull(setting.coerce(0));
        assertNull(setting.coerce(101));
        assertNull(setting.coerce("not-a-number"));
    }

    @Test
    void decimalCoercionNormalizesCommaAndRejectsNonFiniteValues() {
        Setting setting = Setting.decimal("radius", "general", "config.yml", "radius", 0.5, 10.0, 0.5);

        assertEquals(1.25, setting.coerce("1,25"));
        assertEquals(2.346, setting.coerce(2.3456));
        assertNull(setting.coerce(Double.NaN));
        assertNull(setting.coerce(Double.POSITIVE_INFINITY));
        assertNull(setting.coerce(Double.NEGATIVE_INFINITY));
        assertNull(setting.coerce(0.49));
        assertNull(setting.coerce(10.01));
    }

    @Test
    void enumCoercionIsCaseInsensitiveButDoesNotAcceptUnknownOptions() {
        Setting setting = Setting.choice("mode", "general", "config.yml", "mode", List.of("LIMIT", "ALERT"));

        assertEquals("LIMIT", setting.coerce("limit"));
        assertEquals("ALERT", setting.coerce("Alert"));
        assertNull(setting.coerce("disabled"));
        assertNull(setting.coerce(null));
    }

    @Test
    void editorAndListSettingsAreNotTreatedAsSimpleScalarValues() {
        Setting list = Setting.list("worlds", "general", "config.yml", "worlds", "WORLD");
        Setting editor = Setting.editor("limits", "general", "limits.yml", "BLOCKS");

        assertFalse(list.simple());
        assertFalse(editor.simple());
        assertNull(list.coerce("world"));
        assertNull(editor.coerce("BLOCKS"));
    }

    @Test
    void registeredSettingsHaveUniqueIdsAndKnownCategories() {
        List<Setting> settings = Settings.all();
        assertFalse(settings.isEmpty());

        assertEquals(settings.size(), settings.stream().map(Setting::id).distinct().count(),
                "Setting IDs must be unique.");
        for (Setting setting : settings) {
            assertTrue(Settings.CATEGORIES.contains(setting.category()),
                    () -> "Unknown category for setting " + setting.id() + ": " + setting.category());
            assertNotNull(setting.file());
            assertNotNull(setting.type());
        }
    }

    @Test
    void everyRegisteredSettingHasSpanishAndEnglishGuiText() throws Exception {
        var locales = new java.util.HashMap<String, org.bukkit.configuration.file.YamlConfiguration>();
        for (String locale : List.of("es_ES", "en_US")) {
            try (var input = Settings.class.getClassLoader().getResourceAsStream("lang/" + locale + ".yml")) {
                assertNotNull(input, "Missing bundled locale: " + locale);
                locales.put(locale, org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                        new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8)));
            }
        }

        for (Setting setting : Settings.all()) {
            for (String locale : List.of("es_ES", "en_US")) {
                var messages = locales.get(locale);
                assertNotNull(messages.get(setting.nameKey()),
                        () -> "Missing setting name in " + locale + ": " + setting.nameKey());
                assertNotNull(messages.get(setting.descKey()),
                        () -> "Missing setting description in " + locale + ": " + setting.descKey());
            }
        }
    }

    @Test
    void everySimpleSettingHasAValidBundledDefault() throws Exception {
        java.util.Map<String, org.bukkit.configuration.file.YamlConfiguration> defaults = new java.util.HashMap<>();
        for (Setting setting : Settings.all()) {
            if (!setting.simple()) {
                continue;
            }
            var config = defaults.get(setting.file());
            if (config == null) {
                try (var input = Settings.class.getClassLoader().getResourceAsStream(setting.file())) {
                    assertNotNull(input, "Missing bundled resource: " + setting.file());
                    config = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                            new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8));
                    defaults.put(setting.file(), config);
                }
            }
            Object value = config.get(setting.path());
            assertNotNull(value, () -> "Missing default for " + setting.file() + " -> " + setting.path());
            assertNotNull(setting.coerce(value),
                    () -> "Bundled default is invalid for " + setting.id() + ": " + value);
        }
    }
}

package dev.sourcecore.config;

import java.util.List;
import java.util.Locale;

/**
 * Describe un ajuste editable desde la GUI. El texto visible (nombre y explicación)
 * se obtiene de las claves {@code gui.settings.<id>.name} y {@code gui.settings.<id>.desc}.
 */
public record Setting(
        String id,
        String file,
        String path,
        SettingType type,
        String category,
        double min,
        double max,
        double step,
        List<String> options,
        boolean restart) {

    public static Setting bool(String id, String category, String file, String path) {
        return new Setting(id, file, path, SettingType.BOOLEAN, category, 0, 0, 0, List.of(), false);
    }

    public static Setting integer(String id, String category, String file, String path, int min, int max, int step) {
        return new Setting(id, file, path, SettingType.INTEGER, category, min, max, step, List.of(), false);
    }

    public static Setting decimal(String id, String category, String file, String path, double min, double max, double step) {
        return new Setting(id, file, path, SettingType.DOUBLE, category, min, max, step, List.of(), false);
    }

    public static Setting choice(String id, String category, String file, String path, List<String> options) {
        return new Setting(id, file, path, SettingType.ENUM, category, 0, 0, 0, options, false);
    }

    /** Lista de textos; {@code selector}: MATERIAL, ENTITY_TYPE, WORLD o SPAWN_REASON. */
    public static Setting list(String id, String category, String file, String path, String selector) {
        return new Setting(id, file, path, SettingType.LIST, category, 0, 0, 0, List.of(selector), false);
    }

    /** Botón que abre un editor propio: {@code target} es el nombre de un LimitsEditorMenu.Kind o LANGUAGES. */
    public static Setting editor(String id, String category, String file, String target) {
        return new Setting(id, file, "", SettingType.EDITOR, category, 0, 0, 0, List.of(target), false);
    }

    /** true si el ajuste guarda un valor simple que se edita con cambios pendientes. */
    public boolean simple() {
        return type != SettingType.LIST && type != SettingType.EDITOR;
    }

    public Setting needsRestart() {
        return new Setting(id, file, path, type, category, min, max, step, options, true);
    }

    public String nameKey() {
        return "gui.settings." + id + ".name";
    }

    public String descKey() {
        return "gui.settings." + id + ".desc";
    }

    /** Normaliza y valida un valor. Devuelve null si no es válido. */
    public Object coerce(Object value) {
        if (value == null) {
            return null;
        }
        try {
            switch (type) {
                case BOOLEAN:
                    if (value instanceof Boolean b) {
                        return b;
                    }
                    String s = value.toString().toLowerCase(Locale.ROOT);
                    if (s.equals("true") || s.equals("false")) {
                        return Boolean.parseBoolean(s);
                    }
                    return null;
                case INTEGER: {
                    long v;
                    if (value instanceof Number number) {
                        v = number.longValue();
                        // No truncar silenciosamente valores decimales o no finitos procedentes de YAML.
                        if (number.doubleValue() != (double) v) {
                            return null;
                        }
                    } else {
                        v = Long.parseLong(value.toString().trim());
                    }
                    return v < min || v > max ? null : (Object) (int) v;
                }
                case DOUBLE: {
                    double v = value instanceof Number n ? n.doubleValue() : Double.parseDouble(value.toString().trim().replace(',', '.'));
                    if (Double.isNaN(v) || v < min || v > max) {
                        return null;
                    }
                    return Math.round(v * 1000.0) / 1000.0;
                }
                case ENUM: {
                    String v = value.toString().toUpperCase(Locale.ROOT);
                    return options.contains(v) ? v : null;
                }
                case LIST, EDITOR:
                    return null;
                default:
                    return value.toString();
            }
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}

package dev.sourcecore.config;

public enum SettingType {
    BOOLEAN,
    INTEGER,
    DOUBLE,
    STRING,
    ENUM,
    /** Lista de textos editada en un menú propio (la opción indica qué se puede añadir). */
    LIST,
    /** Acceso a un editor propio (límites, idiomas); no guarda un valor simple. */
    EDITOR
}

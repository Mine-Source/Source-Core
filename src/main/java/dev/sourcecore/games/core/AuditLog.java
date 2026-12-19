package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Registros en plugins/SourceGames/logs/: acciones de administración y resultados de partidas. */
public final class AuditLog {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SourceGamesRuntime plugin;
    private final File dir;

    public AuditLog(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "logs");
    }

    /** Acción de administración: quién, qué y detalle. */
    public void admin(String actor, String action, String detail) {
        write("admin.log", LocalDateTime.now().format(STAMP) + " | " + actor + " | " + action + " | " + detail);
    }

    /** Resultado de una partida. */
    public void match(String line) {
        write("events.log", LocalDateTime.now().format(STAMP) + " | " + line);
    }

    private synchronized void write(String file, String line) {
        if (!plugin.getConfig().getBoolean("logs.enabled", true)) return;
        try {
            Files.createDirectories(dir.toPath());
            Files.writeString(new File(dir, file).toPath(), line + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            plugin.getLogger().warning("No se pudo escribir en logs/" + file + ": " + ex.getMessage());
        }
    }
}

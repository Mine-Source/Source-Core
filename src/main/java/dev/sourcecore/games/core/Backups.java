package dev.sourcecore.games.core;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;

/** Copias de seguridad en plugins/SourceGames/backups/ antes de cada cambio de configuración o arenas. */
public final class Backups {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private Backups() {}

    /** Copia el archivo y conserva solo las últimas 'keep' copias de ese archivo. */
    public static void snapshot(File source, File dir, int keep) throws IOException {
        if (!source.exists()) return;
        Files.createDirectories(dir.toPath());
        String base = source.getName().replace(".yml", "");
        File target = new File(dir, base + "-" + LocalDateTime.now().format(STAMP) + ".yml");
        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        prune(dir, base, keep);
    }

    private static void prune(File dir, String base, int keep) {
        File[] files = dir.listFiles((d, n) -> n.startsWith(base + "-") && n.endsWith(".yml"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (int i = 0; i < files.length - Math.max(1, keep); i++) {
            if (!files[i].delete()) files[i].deleteOnExit();
        }
    }
}

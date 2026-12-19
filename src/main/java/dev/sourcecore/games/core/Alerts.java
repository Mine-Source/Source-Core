package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.entity.Player;

/** Avisos al jugador: barra de acción (texto), título grande y sonido, todo desde lang y config. */
public final class Alerts {

    private final SourceGamesRuntime plugin;

    public Alerts(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    /** Texto sobre la barra de acción + sonido opcional. */
    public void actionbar(Player p, String key, String sound, Object... kv) {
        p.sendActionBar(plugin.messages().get(key, kv));
        if (sound != null) plugin.sounds().play(p, sound);
    }

    /** Título grande con subtítulo + sonido opcional. */
    public void title(Player p, String titleKey, String subtitleKey, String sound, Object... kv) {
        plugin.messages().title(p, titleKey, subtitleKey, kv);
        if (sound != null) plugin.sounds().play(p, sound);
    }
}

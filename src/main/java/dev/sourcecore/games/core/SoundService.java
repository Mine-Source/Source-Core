package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/** Sonidos configurados en config.yml -> sounds. */
public final class SoundService {

    private final SourceGamesRuntime plugin;

    public SoundService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    public void play(Player player, String key) {
        Sound sound = resolve(key);
        if (sound != null) player.playSound(sound);
    }

    public void playAll(Iterable<? extends Player> players, String key) {
        Sound sound = resolve(key);
        if (sound == null) return;
        for (Player p : players) p.playSound(sound);
    }

    private Sound resolve(String key) {
        ConfigurationSection s = plugin.getConfig().getConfigurationSection("sounds." + key);
        if (s == null || !s.getBoolean("enabled", true)) return null;
        try {
            Key id = Key.key(s.getString("sound", "minecraft:ui.button.click"));
            return Sound.sound(id, Sound.Source.MASTER,
                    (float) s.getDouble("volume", 1.0), (float) s.getDouble("pitch", 1.0));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Sonido inválido en config.yml (" + key + "): " + ex.getMessage());
            return null;
        }
    }
}

package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Registra la infraestructura de GUI (listeners y entrada de texto) y la libera al apagar. */
public final class MenuManager {

    private final SourceCorePlugin plugin;
    private final MenuListener listener = new MenuListener();
    private final InputManager input;
    private final Map<UUID, Map<String, Object>> pendingSettings = new HashMap<>();

    public MenuManager(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.input = new InputManager(plugin);
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        Bukkit.getPluginManager().registerEvents(input, plugin);
    }

    public InputManager input() {
        return input;
    }

    /** Cambios de ajustes pendientes de guardar de un jugador (id de ajuste -> nuevo valor). */
    public Map<String, Object> pending(Player player) {
        return pendingSettings.computeIfAbsent(player.getUniqueId(), id -> new HashMap<>());
    }

    public void forget(UUID player) {
        pendingSettings.remove(player);
    }

    /** Cierra todos los menús abiertos y libera listeners. */
    public void shutdown() {
        input.shutdown();
        pendingSettings.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                player.closeInventory();
            }
        }
        HandlerList.unregisterAll(listener);
        HandlerList.unregisterAll(input);
    }
}

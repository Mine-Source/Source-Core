package dev.sourcecore.command;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Registra comandos dinámicamente en el CommandMap del servidor, agrupados por módulo propietario,
 * de modo que al desactivar un módulo sus comandos desaparecen por completo (y se restauran los
 * comandos integrados del servidor que se hubieran reemplazado, como /help o /list).
 */
public final class CommandRegistry {

    private static final String FALLBACK_PREFIX = "sourcecore";

    private final SourceCorePlugin plugin;
    private final Map<String, List<SimpleCommand>> byOwner = new LinkedHashMap<>();
    private final Map<SimpleCommand, Map<String, Command>> replaced = new HashMap<>();

    public CommandRegistry(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }


    private static CommandMap commandMap() {
        try {
            return (CommandMap) Bukkit.getServer().getClass().getMethod("getCommandMap").invoke(Bukkit.getServer());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("El servidor no expone CommandMap", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Command> knownCommands(CommandMap map) {
        Class<?> type = map.getClass();
        while (type != null) {
            try {
                var field = type.getDeclaredField("knownCommands");
                field.setAccessible(true);
                return (Map<String, Command>) field.get(map);
            } catch (NoSuchFieldException ex) {
                type = type.getSuperclass();
            } catch (ReflectiveOperationException | RuntimeException ex) {
                break;
            }
        }
        // Sin el mapa mutable no es posible garantizar unregisterAll() ni restaurar comandos
        // integrados reemplazados. Fallar explícitamente evita dejar comandos huérfanos al
        // desactivar módulos o apagar el plugin en forks con internals incompatibles.
        throw new IllegalStateException("El servidor no permite acceder de forma segura al registro de comandos; "
                + "se cancela el registro para evitar comandos que no puedan desregistrarse.");
    }

    public void register(String owner, SimpleCommand... commands) {
        CommandMap map = commandMap();
        Map<String, Command> known = knownCommands(map);
        boolean override = plugin.configs().get("config.yml").getBoolean("commands.override-builtin", false);
        for (SimpleCommand command : commands) {
            Map<String, Command> saved = new HashMap<>();
            List<String> labels = new ArrayList<>();
            labels.add(command.getName().toLowerCase(Locale.ROOT));
            for (String alias : command.getAliases()) {
                labels.add(alias.toLowerCase(Locale.ROOT));
            }
            if (override) {
                for (String label : labels) {
                    Command existing = known.get(label);
                    if (existing != null && isBuiltIn(existing)) {
                        saved.put(label, existing);
                    }
                }
            }
            map.register(FALLBACK_PREFIX, command);
            for (Map.Entry<String, Command> entry : saved.entrySet()) {
                known.put(entry.getKey(), command);
            }
            if (!saved.isEmpty()) {
                replaced.put(command, saved);
            }
            byOwner.computeIfAbsent(owner, key -> new ArrayList<>()).add(command);
        }
    }

    /** Comandos del propio servidor (vanilla, Bukkit, Paper) que SourceCore puede reemplazar. */
    private static boolean isBuiltIn(Command command) {
        String name = command.getClass().getName();
        return name.startsWith("org.bukkit.command.defaults.")
                || name.startsWith("org.bukkit.craftbukkit.")
                || name.startsWith("io.papermc.paper.command.")
                || name.startsWith("net.minecraft.");
    }

    public void unregisterAll(String owner) {
        List<SimpleCommand> commands = byOwner.remove(owner);
        if (commands == null) {
            return;
        }
        CommandMap map = commandMap();
        Map<String, Command> known = knownCommands(map);
        for (SimpleCommand command : commands) {
            command.unregister(map);
            known.values().removeIf(value -> value == command);
            Map<String, Command> saved = replaced.remove(command);
            if (saved != null) {
                for (Map.Entry<String, Command> entry : saved.entrySet()) {
                    known.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    public List<SimpleCommand> commandsOf(String owner) {
        return Collections.unmodifiableList(byOwner.getOrDefault(owner, List.of()));
    }

    public List<SimpleCommand> all() {
        List<SimpleCommand> all = new ArrayList<>();
        for (List<SimpleCommand> list : byOwner.values()) {
            all.addAll(list);
        }
        return all;
    }

    public String ownerOf(SimpleCommand command) {
        for (Map.Entry<String, List<SimpleCommand>> entry : byOwner.entrySet()) {
            if (entry.getValue().contains(command)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** Reenvía el árbol de comandos a los jugadores conectados tras registrar o quitar comandos. */
    public void syncPlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.updateCommands();
        }
    }

    public void unregisterEverything() {
        for (String owner : new ArrayList<>(byOwner.keySet())) {
            unregisterAll(owner);
        }
    }
}

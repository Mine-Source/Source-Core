package dev.sourcecore.command;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

/** Base de todos los comandos: permisos, errores y mensajes localizados en un solo lugar. */
public abstract class SimpleCommand extends Command {

    protected final SourceCorePlugin plugin;
    private final String helpKey;

    protected SimpleCommand(SourceCorePlugin plugin, String name, String permission, String... aliases) {
        super(name, "SourceCore", "/" + name, List.of(aliases));
        this.plugin = plugin;
        this.helpKey = "commands." + name + ".usage";
        setPermission(permission);
    }

    /** Clave de localización con la línea de uso del comando. */
    public String usageKey() {
        return helpKey;
    }

    /** Clave de localización con la descripción del comando. */
    public String descriptionKey() {
        return "commands." + getName() + ".description";
    }

    @Override
    public final boolean execute(CommandSender sender, String label, String[] args) {
        String permission = getPermission();
        if (permission != null && !sender.hasPermission(permission)) {
            plugin.messenger().error(sender, "errors.no-permission");
            return true;
        }
        try {
            run(sender, label, args);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.SEVERE, "Error ejecutando /" + getName(), ex);
            plugin.messenger().error(sender, "errors.internal");
        }
        return true;
    }

    @Override
    public final List<String> tabComplete(CommandSender sender, String alias, String[] args) {
        String permission = getPermission();
        if (permission != null && !sender.hasPermission(permission)) {
            return List.of();
        }
        try {
            List<String> result = complete(sender, args);
            return result == null ? List.of() : result;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Error en el autocompletado de /" + getName(), ex);
            return List.of();
        }
    }

    protected abstract void run(CommandSender sender, String label, String[] args) throws Exception;

    protected List<String> complete(CommandSender sender, String[] args) {
        return List.of();
    }

    protected void usage(CommandSender sender) {
        plugin.messenger().send(sender, "errors.usage",
                dev.sourcecore.lang.Messenger.c("usage", plugin.messenger().component(sender, helpKey)));
    }

    /** Devuelve el jugador remitente o envía un error si es la consola. */
    protected Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        plugin.messenger().error(sender, "errors.player-only");
        return null;
    }

    /** Jugador conectado por nombre; envía error si no existe. */
    protected Player findOnline(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getName().equalsIgnoreCase(name)) {
                    target = online;
                    break;
                }
            }
        }
        // Un jugador oculto para quien ejecuta el comando (vanish) se trata como desconectado.
        if (target != null && sender instanceof Player viewer && !viewer.equals(target) && !viewer.canSee(target)) {
            target = null;
        }
        if (target == null) {
            plugin.messenger().error(sender, "errors.player-not-found", dev.sourcecore.lang.Messenger.p("player", name));
        }
        return target;
    }

    protected boolean hasOther(CommandSender sender, String basePermission) {
        return sender.hasPermission(basePermission + ".others");
    }

    protected static List<String> filter(String prefix, Collection<String> options) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(option);
            }
        }
        return out;
    }

    /** Nombres de jugadores conectados que {@code sender} puede ver (los ocultos por vanish no se sugieren). */
    protected static List<String> onlineNames(CommandSender sender, String prefix) {
        List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!(sender instanceof Player viewer) || viewer.equals(player) || viewer.canSee(player)) {
                names.add(player.getName());
            }
        }
        return filter(prefix, names);
    }

    /** Entero positivo o -1 si no es válido. */
    protected static int parseInt(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }
}

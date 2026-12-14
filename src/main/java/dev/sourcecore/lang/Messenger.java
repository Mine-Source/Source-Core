package dev.sourcecore.lang;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** Envío de mensajes localizados al jugador o a la consola. */
public final class Messenger {

    private final SourceCorePlugin plugin;

    public Messenger(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public static TagResolver p(String name, Object value) {
        return Placeholder.unparsed(name, String.valueOf(value));
    }

    public static TagResolver c(String name, Component value) {
        return Placeholder.component(name, value);
    }

    public Localization localization() {
        return plugin.localization();
    }

    /** Idioma efectivo de un destinatario. */
    public String language(CommandSender sender) {
        if (sender instanceof Player player) {
            return language(player);
        }
        return localization().defaultLanguage();
    }

    public String language(Player player) {
        PlayerData data = plugin.players().get(player.getUniqueId());
        if (plugin.configs().get("config.yml").getBoolean("preferences.allow-language", true)
                && data != null && data.language() != null
                && localization().exists(data.language())
                && plugin.enabledLanguages().contains(data.language())) {
            return data.language();
        }
        return localization().defaultLanguage();
    }

    public Component component(CommandSender sender, String key, TagResolver... resolvers) {
        return localization().component(language(sender), key, resolvers);
    }

    public Component prefixed(CommandSender sender, String key, TagResolver... resolvers) {
        return component(sender, "general.prefix").append(component(sender, key, resolvers));
    }

    /** Texto para nombres y lore de objetos: sin cursiva por defecto. */
    public Component item(CommandSender sender, String key, TagResolver... resolvers) {
        return component(sender, key, resolvers).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /** Líneas de lore (separadas por salto de línea en el archivo de idioma). */
    public List<Component> itemLines(CommandSender sender, String key, TagResolver... resolvers) {
        String raw = localization().raw(language(sender), key);
        List<Component> lines = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return lines;
        }
        for (String line : raw.split("\n")) {
            lines.add(localization().parse(line, resolvers).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        }
        return lines;
    }

    /** Texto plano (sin formato) de una clave; útil para búsquedas y entradas de texto. */
    public String plain(CommandSender sender, String key) {
        String raw = localization().raw(language(sender), key);
        return raw == null ? key : raw;
    }

    public void send(CommandSender sender, String key, TagResolver... resolvers) {
        Platform.send(sender, prefixed(sender, key, resolvers));
    }

    public void sendRaw(CommandSender sender, String key, TagResolver... resolvers) {
        Platform.send(sender, component(sender, key, resolvers));
    }

    public void ok(CommandSender sender, String key, TagResolver... resolvers) {
        send(sender, key, resolvers);
        sound(sender, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.5f, 1.4f);
    }

    public void error(CommandSender sender, String key, TagResolver... resolvers) {
        send(sender, key, resolvers);
        sound(sender, Sound.ENTITY_VILLAGER_NO, 0.5f, 1.0f);
    }

    public void actionBar(Player player, String key, TagResolver... resolvers) {
        PlayerData data = plugin.players().get(player.getUniqueId());
        boolean pref = data == null || data.actionbar();
        if (pref && plugin.configs().get("config.yml").getBoolean("messages.actionbar", true)) {
            player.sendMessage(Platform.legacy(component(player, key, resolvers)));
        } else {
            send(player, key, resolvers);
        }
    }

    /** Reproduce un sonido respetando la preferencia del jugador y la configuración global. */
    public void sound(CommandSender sender, Sound sound, float volume, float pitch) {
        if (!(sender instanceof Player player)) {
            return;
        }
        if (!plugin.configs().get("config.yml").getBoolean("messages.sounds", true)) {
            return;
        }
        PlayerData data = plugin.players().get(player.getUniqueId());
        if (data != null && !data.sounds()) {
            return;
        }
        player.playSound(player.getLocation(), sound, volume, pitch);
    }

    /**
     * Envía un mensaje a todos los jugadores con el permiso indicado (y a la consola),
     * cada uno en su idioma y respetando su preferencia de notificaciones.
     */
    public void notifyStaff(String permission, String key, TagResolver... resolvers) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission(permission)) {
                continue;
            }
            PlayerData data = plugin.players().get(player.getUniqueId());
            if (data != null && !data.notifications()) {
                continue;
            }
            send(player, key, resolvers);
        }
        Platform.send(Bukkit.getConsoleSender(), prefixed(Bukkit.getConsoleSender(), key, resolvers));
    }

    /** Variante con Component ya construido (por ejemplo, con click/hover). */
    public void notifyStaffComponent(String permission, java.util.function.Function<CommandSender, Component> factory) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission(permission)) {
                continue;
            }
            PlayerData data = plugin.players().get(player.getUniqueId());
            if (data != null && !data.notifications()) {
                continue;
            }
            Platform.send(player, factory.apply(player));
        }
        Platform.send(Bukkit.getConsoleSender(), factory.apply(Bukkit.getConsoleSender()));
    }
}

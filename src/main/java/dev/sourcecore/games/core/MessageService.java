package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Textos del plugin en varios idiomas (lang/es.yml, lang/en.yml).
 * Lee primero el archivo editable de la carpeta del plugin y, si falta una clave,
 * usa la del archivo incluido en el jar, y luego el inglés.
 */
public final class MessageService {

    public static final List<String> SUPPORTED = List.of("es", "en");

    private final SourceGamesRuntime plugin;
    private final MiniMessage mini = MiniMessage.miniMessage();
    private final Map<String, YamlConfiguration> bundled = new HashMap<>();
    private YamlConfiguration current = new YamlConfiguration();
    private String code = "es";
    private String prefix = "";

    public MessageService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        String configured = plugin.getConfig().getString("language", "es").toLowerCase(Locale.ROOT);
        code = SUPPORTED.contains(configured) ? configured : "es";
        File file = new File(plugin.getDataFolder(), "lang/" + code + ".yml");
        current = file.exists() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        prefix = raw("prefix");
    }

    /** Cambia el idioma del servidor y lo guarda en config.yml. */
    public void setLanguage(String newCode) {
        if (!SUPPORTED.contains(newCode)) return;
        plugin.getConfig().set("language", newCode);
        plugin.persistConfig();
        reload();
    }

    public String languageCode() {
        return code;
    }

    /** Nombre del idioma activo, escrito en su propio idioma. */
    public String languageName() {
        return raw("lang.name");
    }

    private YamlConfiguration bundled(String lang) {
        return bundled.computeIfAbsent(lang, l -> {
            try (InputStream in = plugin.getResource("lang/" + l + ".yml")) {
                if (in != null) return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            } catch (IOException ex) {
                plugin.getLogger().warning("No se pudo leer lang/" + l + ".yml: " + ex.getMessage());
            }
            return new YamlConfiguration();
        });
    }

    /** Texto crudo (MiniMessage sin procesar) de una clave. */
    public String raw(String key) {
        String value = current.getString(key);
        if (value == null) value = bundled(code).getString(key);
        if (value == null) value = bundled("en").getString(key);
        return value != null ? value : "<red>[" + key + "]";
    }

    /** Lista de textos (por ejemplo, lore). Vacía si la clave no existe. */
    public List<String> list(String key) {
        List<String> value = current.getStringList(key);
        if (value.isEmpty()) value = bundled(code).getStringList(key);
        if (value.isEmpty()) value = bundled("en").getStringList(key);
        return value;
    }

    /** Parsea MiniMessage. Los pares clave/valor se insertan como texto plano (no se interpretan tags). */
    public Component parse(String raw, Object... kv) {
        TagResolver.Builder builder = TagResolver.builder();
        builder.resolver(Placeholder.parsed("prefix", prefix));
        for (int i = 0; i + 1 < kv.length; i += 2) {
            builder.resolver(Placeholder.unparsed(String.valueOf(kv[i]), String.valueOf(kv[i + 1])));
        }
        return mini.deserialize(raw, builder.build());
    }

    public Component get(String key, Object... kv) {
        return parse(raw(key), kv);
    }

    public String plain(String raw) {
        return PlainTextComponentSerializer.plainText().serialize(mini.deserialize(raw));
    }

    public void send(CommandSender to, String key, Object... kv) {
        to.sendMessage(get(key, kv));
    }

    public void broadcast(String key, Object... kv) {
        Bukkit.broadcast(get(key, kv));
    }

    public void title(Player p, String titleKey, String subtitleKey, Object... kv) {
        p.showTitle(Title.title(get(titleKey, kv), get(subtitleKey, kv),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(2), Duration.ofMillis(500))));
    }
}

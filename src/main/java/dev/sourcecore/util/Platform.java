package dev.sourcecore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/**
 * Adaptador de capacidades opcionales del servidor. No enlaza estáticamente con métodos
 * exclusivos de Paper, por lo que la clase también puede cargarse en Spigot.
 */
public final class Platform {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    /** Convierte componentes Adventure al formato Bukkit clásico compatible con Spigot. */
    public static String legacy(Component component) {
        return component == null ? "" : LEGACY.serialize(component);
    }

    /**
     * Converts Adventure components to the legacy chat format exposed by the Bukkit/Spigot API.
     * The net.md_5 classes are part of the server API; this does not add BungeeCord proxy support.
     */
    static BaseComponent[] spigotComponents(Component component) {
        Component safe = component == null ? Component.empty() : component;
        try {
            var json = GsonComponentSerializer.gson().serializeToTree(safe);
            var sourceEvents = new com.google.gson.JsonParser().parse(json.toString());
            normalizeSpigotEvents(json);
            stripSpigotHoverEvents(json);
            BaseComponent[] converted = ComponentSerializer.parse(json.toString());
            if (converted == null) {
                return TextComponent.fromLegacyText(LEGACY.serialize(safe));
            }
            // Bungee's legacy Gson adapter can silently ignore modern click-event payload
            // keys even after normalization. Restore them from the original Adventure JSON.
            restoreSpigotClickEvents(sourceEvents, converted);
            restoreSpigotHoverEvents(sourceEvents, converted);
            return converted;
        } catch (LinkageError | RuntimeException ex) {
            ex.printStackTrace();
            // Keep messages usable if a server exposes an incompatible component runtime.
            return TextComponent.fromLegacyText(LEGACY.serialize(safe));
        }
    }

    private static void stripSpigotHoverEvents(com.google.gson.JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (com.google.gson.JsonElement child : element.getAsJsonArray()) {
                stripSpigotHoverEvents(child);
            }
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        com.google.gson.JsonObject object = element.getAsJsonObject();
        object.remove("hover_event");
        object.remove("hoverEvent");
        object.remove("click_event");
        object.remove("clickEvent");
        for (var entry : object.entrySet()) {
            stripSpigotHoverEvents(entry.getValue());
        }
    }

    private static void restoreSpigotHoverEvents(com.google.gson.JsonElement source, BaseComponent[] target) {
        if (source == null || target == null) {
            return;
        }
        if (source.isJsonArray()) {
            com.google.gson.JsonArray sourceArray = source.getAsJsonArray();
            for (int i = 0; i < Math.min(sourceArray.size(), target.length); i++) {
                restoreSpigotHoverEvents(sourceArray.get(i), new BaseComponent[]{target[i]});
            }
            return;
        }
        if (!source.isJsonObject() || target.length == 0 || target[0] == null) {
            return;
        }

        com.google.gson.JsonObject object = source.getAsJsonObject();
        BaseComponent component = target[0];
        String eventKey = object.has("hover_event") ? "hover_event" : "hoverEvent";
        if (object.has(eventKey) && object.get(eventKey).isJsonObject()) {
            com.google.gson.JsonObject event = object.getAsJsonObject(eventKey);
            String action = event.has("action") ? event.get("action").getAsString() : "";
            if ("show_text".equals(action)) {
                com.google.gson.JsonElement contents = event.has("contents")
                        ? event.get("contents") : event.get("value");
                if (contents != null && !contents.isJsonNull()) {
                    BaseComponent[] hover = contents.isJsonPrimitive()
                            ? TextComponent.fromLegacyText(contents.getAsString())
                            : ComponentSerializer.parse(contents.toString());
                    component.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                            net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT, hover));
                }
            }
        }

        com.google.gson.JsonElement extras = object.get("extra");
        java.util.List<BaseComponent> children = component.getExtra();
        if (extras != null && extras.isJsonArray() && children != null) {
            com.google.gson.JsonArray sourceChildren = extras.getAsJsonArray();
            for (int i = 0; i < Math.min(sourceChildren.size(), children.size()); i++) {
                restoreSpigotHoverEvents(sourceChildren.get(i), new BaseComponent[]{children.get(i)});
            }
        }
    }

    private static void restoreSpigotClickEvents(com.google.gson.JsonElement source, BaseComponent[] target) {
        if (source == null || target == null) {
            return;
        }
        if (source.isJsonArray()) {
            com.google.gson.JsonArray sourceArray = source.getAsJsonArray();
            for (int i = 0; i < Math.min(sourceArray.size(), target.length); i++) {
                restoreSpigotClickEvents(sourceArray.get(i), new BaseComponent[]{target[i]});
            }
            return;
        }
        if (!source.isJsonObject() || target.length == 0 || target[0] == null) {
            return;
        }

        com.google.gson.JsonObject object = source.getAsJsonObject();
        BaseComponent component = target[0];
        String eventKey = object.has("clickEvent") ? "clickEvent" : "click_event";
        if (object.has(eventKey) && object.get(eventKey).isJsonObject()) {
            com.google.gson.JsonObject event = object.getAsJsonObject(eventKey);
            String action = event.has("action") ? event.get("action").getAsString() : "";
            String valueKey = event.has("command") ? "command"
                    : event.has("url") ? "url"
                    : event.has("page") ? "page"
                    : event.has("value") ? "value" : null;
            if (valueKey != null) {
                String value = event.get(valueKey).getAsString();
                net.md_5.bungee.api.chat.ClickEvent.Action mapped = switch (action) {
                    case "open_url" -> net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL;
                    case "open_file" -> net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_FILE;
                    case "run_command" -> net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND;
                    case "suggest_command" -> net.md_5.bungee.api.chat.ClickEvent.Action.SUGGEST_COMMAND;
                    case "change_page" -> net.md_5.bungee.api.chat.ClickEvent.Action.CHANGE_PAGE;
                    case "copy_to_clipboard" -> net.md_5.bungee.api.chat.ClickEvent.Action.COPY_TO_CLIPBOARD;
                    default -> null;
                };
                if (mapped != null) {
                    component.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(mapped, value));
                }
            }
        }

        com.google.gson.JsonElement extras = object.get("extra");
        java.util.List<BaseComponent> children = component.getExtra();
        if (extras != null && extras.isJsonArray() && children != null) {
            com.google.gson.JsonArray sourceChildren = extras.getAsJsonArray();
            for (int i = 0; i < Math.min(sourceChildren.size(), children.size()); i++) {
                restoreSpigotClickEvents(sourceChildren.get(i), new BaseComponent[]{children.get(i)});
            }
        }
    }

    /**
     * Adventure 4.25 emits the modern snake_case event representation. The
     * Bukkit/Spigot BaseComponent serializer consumes the legacy camelCase form.
     */
    private static void normalizeSpigotEvents(com.google.gson.JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (com.google.gson.JsonElement child : element.getAsJsonArray()) {
                normalizeSpigotEvents(child);
            }
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }

        com.google.gson.JsonObject object = element.getAsJsonObject();
        for (var entry : object.entrySet()) {
            normalizeSpigotEvents(entry.getValue());
        }

        if (object.has("click_event")) {
            com.google.gson.JsonObject event = object.remove("click_event").getAsJsonObject();
            String payloadKey = event.has("command") ? "command"
                    : event.has("url") ? "url"
                    : event.has("page") ? "page" : null;
            if (payloadKey != null) {
                com.google.gson.JsonElement payload = event.remove(payloadKey);
                event.add("value", payload.isJsonPrimitive()
                        ? new com.google.gson.JsonPrimitive(payload.getAsString()) : payload);
            }
            object.add("clickEvent", event);
        }

        if (object.has("hover_event")) {
            com.google.gson.JsonObject event = object.remove("hover_event").getAsJsonObject();
            com.google.gson.JsonElement contents = event.remove("contents");
            if (contents != null) {
                if ("show_text".equals(event.has("action") ? event.get("action").getAsString() : "")
                        && !contents.isJsonArray()) {
                    com.google.gson.JsonArray legacyValue = new com.google.gson.JsonArray();
                    if (contents.isJsonPrimitive()) {
                        com.google.gson.JsonObject text = new com.google.gson.JsonObject();
                        text.add("text", contents);
                        legacyValue.add(text);
                    } else {
                        legacyValue.add(contents);
                    }
                    event.add("value", legacyValue);
                } else {
                    event.add("value", contents);
                }
            }
            object.add("hoverEvent", event);
        }
    }

    public static void send(CommandSender sender, Component component) {
        if (sender != null && component != null) {
            sender.spigot().sendMessage(spigotComponents(component));
        }
    }

    /** Envía un componente en la barra de acción usando la API Spigot disponible en Paper y Purpur. */
    public static void actionBar(Player player, Component component) {
        if (player == null || component == null) {
            return;
        }
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, spigotComponents(component));
    }

    private Platform() {
    }

    /** TPS (media de 1 minuto), o -1 cuando la plataforma no expone la métrica. */
    public static double tps() {
        Object value = invokeStatic(Bukkit.class, "getTPS");
        if (value instanceof double[] tps && tps.length > 0 && Double.isFinite(tps[0])) {
            return Math.min(20.0, tps[0]);
        }
        return -1.0;
    }

    /** Tiempo medio de tick en ms, o -1 cuando no está disponible. */
    public static double mspt() {
        Object value = invokeStatic(Bukkit.class, "getAverageTickTime");
        return value instanceof Number number && Double.isFinite(number.doubleValue())
                ? number.doubleValue() : -1.0;
    }

    /**
     * Contador monotónico de ticks. En Paper usa el contador nativo; en Spigot
     * devuelve una aproximación basada en reloj monotónico (20 ticks/s).
     */
    public static long currentTick() {
        Object value = invokeStatic(Bukkit.class, "getCurrentTick");
        return value instanceof Number number ? number.longValue() : System.nanoTime() / 50_000_000L;
    }

    public static boolean isPaper() {
        try {
            Class.forName("io.papermc.paper.event.player.AsyncChatEvent", false, Platform.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }


    public static int playerCount(World world) {
        return world.getPlayers().size();
    }

    public static int loadedChunkCount(World world) {
        return world.getLoadedChunks().length;
    }

    public static int loadedEntityCount(World world) {
        return world.getEntities().size();
    }

    public static int loadedTileEntityCount(World world) {
        int total = 0;
        for (org.bukkit.Chunk chunk : world.getLoadedChunks()) {
            total += chunk.getTileEntities().length;
        }
        return total;
    }

    public static double x(Entity entity) {
        return entity.getLocation().getX();
    }

    public static double y(Entity entity) {
        return entity.getLocation().getY();
    }

    public static double z(Entity entity) {
        return entity.getLocation().getZ();
    }

    public static boolean hasCustomName(Entity entity) {
        return entity.getCustomName() != null;
    }

    public static boolean itemWillAge(Item item) {
        return booleanMethod(item, "willAge", true);
    }

    public static boolean itemCanPlayerPickup(Item item) {
        return booleanMethod(item, "canPlayerPickup", true);
    }

    public static boolean itemCanMobPickup(Item item) {
        return booleanMethod(item, "canMobPickup", true);
    }

    public static boolean itemUnlimitedLifetime(Item item) {
        return booleanMethod(item, "isUnlimitedLifetime", false);
    }

    public static double itemHealth(Item item) {
        Object value = invoke(item, "getHealth");
        return value instanceof Number number ? number.doubleValue() : 5.0;
    }

    public static boolean isSolid(Block block) {
        return block.getType().isSolid();
    }

    private static boolean booleanMethod(Object target, String name, boolean fallback) {
        Object value = invoke(target, name);
        return value instanceof Boolean result ? result : fallback;
    }

    private static Object invoke(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }

    private static Object invokeStatic(Class<?> owner, String methodName) {
        try {
            Method method = owner.getMethod(methodName);
            return method.invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }
}

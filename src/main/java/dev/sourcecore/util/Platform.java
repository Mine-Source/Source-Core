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
import java.util.concurrent.CompletableFuture;

/**
 * Adaptador de capacidades opcionales del servidor. No enlaza estáticamente con métodos
 * exclusivos de Paper, por lo que la clase también puede cargarse en Spigot.
 */
public final class Platform {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    /**
     * Loads a destination chunk without forcing a synchronous chunk load. Paper's asynchronous
     * API is invoked reflectively; on Spigot an unloaded destination is rejected rather than
     * blocking the main thread.
     */
    public static CompletableFuture<Boolean> loadChunkAsync(World world, int chunkX, int chunkZ) {
        if (world == null) return CompletableFuture.failedFuture(new IllegalArgumentException("World is null."));
        if (world.isChunkLoaded(chunkX, chunkZ)) return CompletableFuture.completedFuture(true);
        try {
            Method method = world.getClass().getMethod("getChunkAtAsync", int.class, int.class);
            Object result = method.invoke(world, chunkX, chunkZ);
            if (result instanceof CompletableFuture<?> future) {
                return future.thenApply(chunk -> chunk != null);
            }
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Server async chunk loader returned an unsupported result."));
        } catch (NoSuchMethodException unsupported) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException(
                    "This server cannot asynchronously load an unloaded destination chunk; refusing a synchronous load."));
        } catch (ReflectiveOperationException | LinkageError failure) {
            return CompletableFuture.failedFuture(new IllegalStateException("Could not load destination chunk asynchronously.", failure));
        }
    }

    /** Convierte componentes Adventure al formato Bukkit clásico compatible con Spigot. */
    public static String legacy(Component component) {
        return component == null ? "" : LEGACY.serialize(component);
    }

    /**
     * Converts Adventure JSON to Bukkit/Spigot chat components without invoking
     * Bungee's static Gson parser, which is not binary-compatible with every server Gson.
     */
    static BaseComponent[] spigotComponents(Component component) {
        Component safe = component == null ? Component.empty() : component;
        try {
            com.google.gson.JsonElement json = GsonComponentSerializer.gson().serializeToTree(safe);
            BaseComponent[] converted = convertSpigotComponent(json);
            return converted.length == 0
                    ? TextComponent.fromLegacyText(LEGACY.serialize(safe))
                    : converted;
        } catch (LinkageError | RuntimeException ex) {
            // Preserve readable output if a server exposes an incompatible component runtime.
            return TextComponent.fromLegacyText(LEGACY.serialize(safe));
        }
    }

    private static BaseComponent[] convertSpigotComponent(com.google.gson.JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return new BaseComponent[0];
        }
        if (element.isJsonArray()) {
            java.util.List<BaseComponent> result = new java.util.ArrayList<>();
            for (com.google.gson.JsonElement child : element.getAsJsonArray()) {
                java.util.Collections.addAll(result, convertSpigotComponent(child));
            }
            return result.toArray(BaseComponent[]::new);
        }
        if (element.isJsonPrimitive()) {
            return TextComponent.fromLegacyText(element.getAsString());
        }
        if (!element.isJsonObject()) {
            return new BaseComponent[0];
        }

        com.google.gson.JsonObject object = element.getAsJsonObject();
        String text = object.has("text") && object.get("text").isJsonPrimitive()
                ? object.get("text").getAsString()
                : object.has("translate") ? object.get("translate").getAsString()
                : object.has("keybind") ? object.get("keybind").getAsString()
                : object.has("selector") ? object.get("selector").getAsString() : "";
        TextComponent converted = new TextComponent(text);

        if (object.has("color") && object.get("color").isJsonPrimitive()) {
            String color = object.get("color").getAsString();
            try {
                converted.setColor(color.startsWith("#")
                        ? net.md_5.bungee.api.ChatColor.of(color)
                        : net.md_5.bungee.api.ChatColor.valueOf(color.toUpperCase(java.util.Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // Unknown/custom color names are omitted; text and supported formatting remain.
            }
        }
        if (object.has("bold")) converted.setBold(object.get("bold").getAsBoolean());
        if (object.has("italic")) converted.setItalic(object.get("italic").getAsBoolean());
        if (object.has("underlined")) converted.setUnderlined(object.get("underlined").getAsBoolean());
        if (object.has("strikethrough")) converted.setStrikethrough(object.get("strikethrough").getAsBoolean());
        if (object.has("obfuscated")) converted.setObfuscated(object.get("obfuscated").getAsBoolean());
        if (object.has("insertion")) converted.setInsertion(object.get("insertion").getAsString());

        com.google.gson.JsonElement clickElement = object.has("click_event")
                ? object.get("click_event") : object.get("clickEvent");
        if (clickElement != null && clickElement.isJsonObject()) {
            com.google.gson.JsonObject event = clickElement.getAsJsonObject();
            String action = event.has("action") ? event.get("action").getAsString() : "";
            String valueKey = event.has("command") ? "command"
                    : event.has("url") ? "url"
                    : event.has("page") ? "page"
                    : event.has("value") ? "value" : null;
            if (valueKey != null) {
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
                    converted.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
                            mapped, event.get(valueKey).getAsString()));
                }
            }
        }

        com.google.gson.JsonElement hoverElement = object.has("hover_event")
                ? object.get("hover_event") : object.get("hoverEvent");
        if (hoverElement != null && hoverElement.isJsonObject()) {
            com.google.gson.JsonObject event = hoverElement.getAsJsonObject();
            String action = event.has("action") ? event.get("action").getAsString() : "";
            if ("show_text".equals(action)) {
                com.google.gson.JsonElement value = event.has("contents")
                        ? event.get("contents") : event.get("value");
                if (value != null && !value.isJsonNull()) {
                    BaseComponent[] hover = convertSpigotComponent(value);
                    if (hover.length > 0) {
                        converted.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT, hover));
                    }
                }
            }
        }

        if (object.has("extra") && object.get("extra").isJsonArray()) {
            for (com.google.gson.JsonElement child : object.getAsJsonArray("extra")) {
                for (BaseComponent extra : convertSpigotComponent(child)) {
                    converted.addExtra(extra);
                }
            }
        }
        return new BaseComponent[]{converted};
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

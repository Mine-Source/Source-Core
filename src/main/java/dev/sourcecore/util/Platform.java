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

    static BaseComponent[] bungee(Component component) {
        Component safe = component == null ? Component.empty() : component;
        try {
            String json = GsonComponentSerializer.gson().serialize(safe);
            BaseComponent[] converted = ComponentSerializer.parse(json);
            return converted == null ? TextComponent.fromLegacyText(LEGACY.serialize(safe)) : converted;
        } catch (LinkageError | RuntimeException ex) {
            // Keep messages and commands usable if a server exposes an incompatible Adventure runtime.
            return TextComponent.fromLegacyText(LEGACY.serialize(safe));
        }
    }

    public static void send(CommandSender sender, Component component) {
        if (sender != null && component != null) {
            sender.spigot().sendMessage(bungee(component));
        }
    }

    /** Envía un componente en la barra de acción usando la API Spigot disponible en Paper y Purpur. */
    public static void actionBar(Player player, Component component) {
        if (player == null || component == null) {
            return;
        }
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, bungee(component));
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

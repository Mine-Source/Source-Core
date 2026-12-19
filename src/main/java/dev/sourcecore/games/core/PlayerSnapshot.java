package dev.sourcecore.games.core;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Estado original de un jugador antes de entrar a un evento. */
public final class PlayerSnapshot {

    private final ItemStack[] storage;
    private final ItemStack[] armor;
    private final ItemStack offHand;
    private final double health;
    private final int food;
    private final float saturation;
    private final int exp;
    private final int level;
    private final float expProgress;
    private final int heldSlot;
    private final GameMode gameMode;
    private final Location location;
    private final boolean allowFlight;
    private final boolean flying;
    private final float walkSpeed;
    private final float flySpeed;
    private final List<PotionEffect> effects;

    private PlayerSnapshot(ItemStack[] storage, ItemStack[] armor, ItemStack offHand, double health, int food,
                           float saturation, int exp, int level, float expProgress, int heldSlot,
                           GameMode gameMode, Location location, boolean allowFlight,
                           boolean flying, float walkSpeed, float flySpeed, List<PotionEffect> effects) {
        this.storage = storage;
        this.armor = armor;
        this.offHand = offHand;
        this.health = health;
        this.food = food;
        this.saturation = saturation;
        this.exp = exp;
        this.level = level;
        this.expProgress = expProgress;
        this.heldSlot = heldSlot;
        this.gameMode = gameMode;
        this.location = location;
        this.allowFlight = allowFlight;
        this.flying = flying;
        this.walkSpeed = walkSpeed;
        this.flySpeed = flySpeed;
        this.effects = effects;
    }

    public static PlayerSnapshot capture(Player p) {
        PlayerInventory inv = p.getInventory();
        return new PlayerSnapshot(
                copy(inv.getStorageContents()),
                copy(inv.getArmorContents()),
                cloneItem(inv.getItemInOffHand()),
                Math.min(p.getHealth(), maxHealth(p)),
                p.getFoodLevel(),
                p.getSaturation(),
                p.getTotalExperience(),
                p.getLevel(),
                p.getExp(),
                inv.getHeldItemSlot(),
                p.getGameMode(),
                p.getLocation().clone(),
                p.getAllowFlight(),
                p.isFlying(),
                p.getWalkSpeed(),
                p.getFlySpeed(),
                new ArrayList<>(p.getActivePotionEffects()));
    }

    /** Posición original (al inscribirse). Puede ser null si no se guardó. */
    public Location location() {
        return location;
    }

    public void restore(Player p) {
        PlayerInventory inv = p.getInventory();
        inv.clear();
        inv.setStorageContents(copyToLength(storage, inv.getStorageContents().length));
        inv.setArmorContents(copyToLength(armor, inv.getArmorContents().length));
        inv.setItemInOffHand(cloneItem(offHand));
        inv.setHeldItemSlot(Math.max(0, Math.min(8, heldSlot)));

        for (PotionEffect active : p.getActivePotionEffects()) {
            p.removePotionEffect(active.getType());
        }
        for (PotionEffect effect : effects) {
            p.addPotionEffect(effect);
        }

        p.setGameMode(gameMode);
        p.setAllowFlight(allowFlight);
        p.setFlying(flying && allowFlight);
        p.setWalkSpeed(clampFinite(walkSpeed, 0.2f, -1f, 1f));
        p.setFlySpeed(clampFinite(flySpeed, 0.1f, -1f, 1f));
        p.setFoodLevel(Math.max(0, Math.min(20, food)));
        p.setSaturation(clampFinite(saturation, 5f, 0f, 20f));
        p.setLevel(Math.max(0, Math.min(21863, level)));
        p.setExp(clampFinite(expProgress, 0f, 0f, 0.999999f));
        p.setTotalExperience(Math.max(0, exp));
        double max = maxHealth(p);
        double safeHealth = Double.isFinite(health) ? Math.max(0.1, Math.min(health, max)) : max;
        p.setHealth(safeHealth);
        if (location != null && location.getWorld() != null
                && Double.isFinite(location.getX()) && Double.isFinite(location.getY())
                && Double.isFinite(location.getZ())) p.teleport(location);
    }

    public void writeTo(ConfigurationSection s) {
        s.set("storage", Arrays.asList(storage));
        s.set("armor", Arrays.asList(armor));
        s.set("offhand", offHand);
        s.set("health", health);
        s.set("food", food);
        s.set("saturation", saturation);
        s.set("exp", exp);
        s.set("level", level);
        s.set("exp-progress", expProgress);
        s.set("held-slot", heldSlot);
        s.set("gamemode", gameMode.name());
        s.set("location", location);
        s.set("allow-flight", allowFlight);
        s.set("flying", flying);
        s.set("walk-speed", walkSpeed);
        s.set("fly-speed", flySpeed);
        s.set("effects", effects);
    }

    public static PlayerSnapshot readFrom(ConfigurationSection s) {
        int totalExp = Math.max(0, s.getInt("exp", 0));
        int savedLevel = s.contains("level") ? Math.max(0, s.getInt("level")) : levelFromTotal(totalExp);
        float savedProgress = s.contains("exp-progress")
                ? (float) Math.max(0.0, Math.min(0.999999, s.getDouble("exp-progress")))
                : progressFromTotal(totalExp, savedLevel);
        return new PlayerSnapshot(
                toItems(s.getList("storage"), 36),
                toItems(s.getList("armor"), 4),
                s.get("offhand") instanceof ItemStack offhand ? offhand.clone() : null,
                s.getDouble("health", 20.0),
                s.getInt("food", 20),
                (float) s.getDouble("saturation", 5.0),
                totalExp,
                savedLevel,
                savedProgress,
                Math.max(0, Math.min(8, s.getInt("held-slot", 0))),
                safeGameMode(s.getString("gamemode", "SURVIVAL")),
                s.get("location") instanceof Location location ? location : null,
                s.getBoolean("allow-flight", false),
                s.getBoolean("flying", false),
                (float) s.getDouble("walk-speed", 0.2),
                (float) s.getDouble("fly-speed", 0.1),
                toEffects(s.getList("effects")));
    }

    /** Compatibilidad con snapshots 1.4.1 y anteriores, que solo guardaban experiencia total. */
    private static int levelFromTotal(int total) {
        int level = 0;
        int remaining = Math.max(0, total);
        while (level < 21863) {
            int needed = xpToNext(level);
            if (remaining < needed) break;
            remaining -= needed;
            level++;
        }
        return level;
    }

    private static float progressFromTotal(int total, int level) {
        int remaining = Math.max(0, total);
        int current = 0;
        for (int i = 0; i < level && i < 21863; i++) {
            remaining -= xpToNext(i);
            current++;
        }
        return Math.max(0f, Math.min(0.999999f, (float) Math.max(0, remaining) / xpToNext(current)));
    }

    private static int xpToNext(int level) {
        if (level <= 15) return 2 * level + 7;
        if (level <= 30) return 5 * level - 38;
        return 9 * level - 158;
    }

    private static GameMode safeGameMode(String value) {
        try {
            return GameMode.valueOf(value == null ? "SURVIVAL" : value.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return GameMode.SURVIVAL;
        }
    }

    private static double maxHealth(Player p) {
        AttributeInstance attr = p.getAttribute(Attribute.MAX_HEALTH);
        return attr == null ? 20.0 : attr.getValue();
    }

    private static ItemStack cloneItem(ItemStack item) {
        return item == null ? null : item.clone();
    }

    private static ItemStack[] copy(ItemStack[] source) {
        ItemStack[] out = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) out[i] = cloneItem(source[i]);
        return out;
    }

    private static ItemStack[] toItems(List<?> list, int expectedLength) {
        ItemStack[] out = new ItemStack[expectedLength];
        if (list == null) return out;
        for (int i = 0; i < Math.min(out.length, list.size()); i++) {
            out[i] = list.get(i) instanceof ItemStack item ? item.clone() : null;
        }
        return out;
    }

    private static ItemStack[] copyToLength(ItemStack[] source, int length) {
        ItemStack[] out = new ItemStack[length];
        if (source == null) return out;
        for (int i = 0; i < Math.min(source.length, length); i++) out[i] = cloneItem(source[i]);
        return out;
    }

    private static float clampFinite(float value, float fallback, float min, float max) {
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }

    private static List<PotionEffect> toEffects(List<?> list) {
        List<PotionEffect> out = new ArrayList<>();
        if (list == null) return out;
        for (Object o : list) {
            if (o instanceof PotionEffect e) out.add(e);
        }
        return out;
    }
}

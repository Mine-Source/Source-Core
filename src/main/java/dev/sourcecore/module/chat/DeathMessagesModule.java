package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Configurable death announcements migrated from SourceChat. */
public final class DeathMessagesModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private volatile boolean enabled;
    private volatile boolean hideMessages;
    private volatile Set<String> disabledWorlds = Set.of();
    private volatile Map<String, List<String>> messages = Map.of();
    private volatile String weaponNone = "sus puños";
    private volatile String unknownKiller = "???";

    public DeathMessagesModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "death-messages"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("deaths.yml");
        enabled = config.getBoolean("enabled", true);
        hideMessages = config.getBoolean("hide-messages", false);
        disabledWorlds = Set.copyOf(new HashSet<>(config.getStringList("disabled-worlds")));
        weaponNone = clean(config.getString("weapon-none", "sus puños"), 64, "sus puños");
        unknownKiller = clean(config.getString("unknown-killer", "???"), 64, "???");
        Map<String, List<String>> loaded = new HashMap<>();
        ConfigurationSection section = config.getConfigurationSection("messages");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                List<String> values = section.isList(key) ? section.getStringList(key)
                        : List.of(section.getString(key, ""));
                List<String> safe = values.stream().filter(value -> value != null && !value.isBlank())
                        .limit(100).map(value -> clean(value, 512, "")).filter(value -> !value.isBlank()).toList();
                if (!safe.isEmpty()) loaded.put(key.toLowerCase(Locale.ROOT), safe);
            }
        }
        messages = Map.copyOf(loaded);
    }

    @Override
    public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!enabled) return;
        Player victim = event.getPlayer();
        if (disabledWorlds.contains(victim.getWorld().getName())) return;
        if (hideMessages) {
            event.deathMessage(null);
            return;
        }

        Entity killer = resolveKiller(victim);
        String category;
        String weapon = weaponNone;
        if (killer instanceof Player attacker && !attacker.equals(victim)) {
            category = "player";
            ItemStack held = attacker.getInventory().getItemInMainHand();
            if (held != null && !held.getType().isAir()) {
                Component display = held.hasItemMeta() && held.getItemMeta().hasDisplayName()
                        ? held.getItemMeta().displayName() : null;
                weapon = display == null ? pretty(held.getType()) : PlainTextComponentSerializer.plainText().serialize(display);
                weapon = clean(weapon, 96, weaponNone);
            }
        } else if (killer != null && !killer.equals(victim)) {
            category = "mob";
        } else {
            category = causeKey(victim.getLastDamageCause());
            killer = null;
        }

        List<String> choices = messages.get(category);
        if (choices == null && "mob".equals(category)) choices = messages.get("entity_attack");
        if (choices == null) choices = messages.get("default");
        if (choices == null || choices.isEmpty()) return;

        String raw = choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
        String killerName = killer == null ? unknownKiller
                : killer instanceof Player player ? player.getName() : killer.getName();
        var location = victim.getLocation();
        String rendered = raw.replace("%player%", victim.getName())
                .replace("%displayname%", PlainTextComponentSerializer.plainText().serialize(victim.displayName()))
                .replace("%killer%", killerName)
                .replace("%weapon%", weapon)
                .replace("%world%", victim.getWorld().getName())
                .replace("%x%", Integer.toString(location.getBlockX()))
                .replace("%y%", Integer.toString(location.getBlockY()))
                .replace("%z%", Integer.toString(location.getBlockZ()));
        event.deathMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(rendered));
    }

    private static Entity resolveKiller(Player victim) {
        Player direct = victim.getKiller();
        if (direct != null) return direct;
        EntityDamageEvent last = victim.getLastDamageCause();
        if (!(last instanceof EntityDamageByEntityEvent byEntity)) return null;
        Entity damager = byEntity.getDamager();
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) return shooter;
        return damager;
    }

    private static String causeKey(EntityDamageEvent last) {
        if (last == null) return "default";
        return switch (last.getCause()) {
            case BLOCK_EXPLOSION, ENTITY_EXPLOSION -> "explosion";
            case FIRE, FIRE_TICK, HOT_FLOOR -> "fire";
            case FALL -> "fall";
            case DROWNING -> "drowning";
            case VOID -> "void";
            case STARVATION -> "starvation";
            case POISON, MAGIC, WITHER -> "magic";
            case LAVA -> "lava";
            case SUFFOCATION -> "suffocation";
            case LIGHTNING -> "lightning";
            case CONTACT -> "contact";
            case FREEZE -> "freeze";
            default -> last.getCause().name().toLowerCase(Locale.ROOT);
        };
    }

    private static String pretty(Material material) {
        String[] parts = material.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.toString();
    }

    private static String clean(String value, int max, String fallback) {
        if (value == null) return fallback;
        String safe = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return safe.length() > max ? safe.substring(0, max) : safe;
    }
}

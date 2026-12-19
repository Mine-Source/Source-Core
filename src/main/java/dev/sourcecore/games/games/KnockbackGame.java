package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;
import java.util.UUID;

/** Knockback FFA: todos contra todos con cetros de retroceso. Gana quien llegue a las bajas objetivo. */
public final class KnockbackGame extends MiniGame {

    private final int killsToWin;
    private final int stickKnockback;

    public KnockbackGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
        this.killsToWin = cfg.getInt("kills-to-win", 10);
        this.stickKnockback = cfg.getInt("stick-knockback", 2);
    }

    @Override
    public String id() { return "knockback"; }

    @Override
    public boolean endsWhenOneLeft() { return false; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        p.setFoodLevel(20);
        p.setSaturation(20f);
        ItemStack stick = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = stick.getItemMeta();
        meta.displayName(plugin.messages().parse("<!italic><gold><bold>Cetro de retroceso</bold></gold>"));
        meta.addEnchant(Enchantment.KNOCKBACK, stickKnockback, true);
        stick.setItemMeta(meta);
        p.getInventory().setItem(0, stick);
    }

    @Override
    public void onAttack(Player attacker, Player victim, EntityDamageByEntityEvent e) {
        // El daño y el retroceso son normales: no se cancela.
    }

    /** Solo la caída puede eliminar en este modo; fuego, lava y asfixia se cancelan para evitar muertes injustas. */
    @Override
    public void onEnvironmentDamage(Player p, org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getCause() != org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL) e.setCancelled(true);
    }

    @Override
    public void onDeath(Player victim, PlayerDeathEvent e) {
        e.getDrops().clear();
        Player killer = victim.getKiller();
        if (killer == null || !session.isAlive(killer.getUniqueId())) return;
        int kills = session.addScore(killer.getUniqueId(), 1);
        if (kills >= killsToWin) {
            session.finishSoon(List.of(killer.getUniqueId()));
        }
    }

    @Override
    public void onRespawn(Player p, PlayerRespawnEvent e) {
        e.setRespawnLocation(session.arena().randomSpawn());
        Bukkit.getScheduler().runTask(plugin.core(), () -> {
            if (p.isOnline()) prepare(p);
        });
    }

    @Override
    public void onFall(Player p) {
        p.teleport(session.arena().randomSpawn());
    }

    @Override
    public List<UUID> onTimeLimit() {
        return session.topScorers();
    }
}

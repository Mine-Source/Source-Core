package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Spleef: sólo se pueden romper bloques del suelo. Quien quede en pie gana. */
public final class SpleefGame extends MiniGame {

    private final Material floorMaterial;

    public SpleefGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
        Material m = Material.matchMaterial(cfg.getString("block-material", "SNOW_BLOCK"));
        this.floorMaterial = m == null ? Material.SNOW_BLOCK : m;
    }

    @Override
    public String id() { return "spleef"; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        ItemStack shovel = new ItemStack(Material.DIAMOND_SHOVEL);
        ItemMeta meta = shovel.getItemMeta();
        meta.setUnbreakable(true);
        meta.displayName(plugin.messages().parse("<!italic><aqua><bold>Pala de Spleef</bold></aqua>"));
        shovel.setItemMeta(meta);
        p.getInventory().setItem(0, shovel);
    }

    @Override
    public void onBlockBreak(Player p, BlockBreakEvent e) {
        if (!session.arena().contains(e.getBlock().getLocation()) || e.getBlock().getType() != floorMaterial) {
            e.setCancelled(true);
            return;
        }
        session.recordBlock(e.getBlock());
        e.setDropItems(false);
        e.setExpToDrop(0);
    }
}

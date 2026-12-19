package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.World;
import org.bukkit.util.BoundingBox;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Block Party: en cada ronda aparece un color objetivo. Al terminar la ronda, los bloques que no
 * son del color se eliminan y quien se quede sin suelo cae. Las rondas se acortan progresivamente.
 */
public final class BlockPartyGame extends MiniGame {

    private final List<Material> colors = new ArrayList<>();
    private final int baseRoundSeconds;
    private final int minRoundSeconds;
    private final Random random = new Random();

    private int round;
    private int roundLeft;
    private Material target;
    private boolean roundActive;

    public BlockPartyGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
        for (String name : cfg.getStringList("colors")) {
            Material m = Material.matchMaterial(name);
            if (m != null) colors.add(m);
        }
        if (colors.isEmpty()) colors.add(Material.WHITE_WOOL);
        this.baseRoundSeconds = cfg.getInt("round-seconds", 10);
        this.minRoundSeconds = cfg.getInt("rounds-min-seconds-floor", 3);
    }

    @Override
    public String id() { return "blockparty"; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
    }

    @Override
    public void onStart() {
        startRound();
    }

    @Override
    public void onSecond(int elapsed) {
        if (!roundActive) return;
        roundLeft--;
        if (roundLeft <= 0) endRound();
    }

    private void startRound() {
        if (!session.isRunning()) return;
        round++;
        roundLeft = Math.max(minRoundSeconds, baseRoundSeconds - (round - 1));
        target = colors.get(random.nextInt(colors.size()));

        int[] solidCount = {0};
        Block[] selected = {null};
        forEachFloorBlock(b -> {
            if (b.getType().isAir()) return;
            session.recordBlock(b);
            b.setType(colors.get(random.nextInt(colors.size())), false);
            // Reservoir sampling: escoger un bloque uniforme sin crear una lista de toda la arena.
            solidCount[0]++;
            if (random.nextInt(solidCount[0]) == 0) selected[0] = b;
        });
        if (selected[0] == null) {
            session.finishSoon(List.of());
            return;
        }
        selected[0].setType(target, false);

        String name = target.name().replace("_WOOL", "").toLowerCase(Locale.ROOT);
        for (UUID id : session.aliveIds()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.sendActionBar(plugin.messages().parse(
                        "<gradient:#f9f586:#f5b400><bold>Busca: " + name + "</bold></gradient>"));
            }
        }
        roundActive = true;
    }

    private void endRound() {
        roundActive = false;
        int[] remaining = {0};
        forEachFloorBlock(b -> {
            if (b.getType().isAir()) return;
            if (b.getType() == target) {
                remaining[0]++;
            } else {
                session.recordBlock(b);
                b.setType(Material.AIR, false);
            }
        });
        if (remaining[0] == 0) {
            // No queda ningún bloque del color: todos caen a la vez, así que es empate.
            session.finishSoon(List.of());
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin.core(), this::startRound, 40L);
    }

    /** Recorre la planta de la arena sin materializar una lista de bloques. */
    private void forEachFloorBlock(Consumer<Block> action) {
        BoundingBox bounds = session.arena().bounds();
        World world = Bukkit.getWorld(session.arena().world());
        if (bounds == null || world == null) return;
        int minX = (int) Math.floor(bounds.getMinX());
        int maxX = (int) Math.ceil(bounds.getMaxX());
        int minZ = (int) Math.floor(bounds.getMinZ());
        int maxZ = (int) Math.ceil(bounds.getMaxZ());
        int y = session.arena().floorY();
        for (int x = minX; x < maxX; x++) {
            for (int z = minZ; z < maxZ; z++) {
                action.accept(world.getBlockAt(x, y, z));
            }
        }
    }

    @Override
    public void onCleanup() {
        roundActive = false;
    }
}

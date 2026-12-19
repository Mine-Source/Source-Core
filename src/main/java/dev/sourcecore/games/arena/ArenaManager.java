package dev.sourcecore.games.arena;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.Backups;
import dev.sourcecore.games.core.SafetyRules;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Administra las arenas. Los datos viven en data/arenas.yml (copia de seguridad antes de cada guardado). */
public final class ArenaManager {

    private final SourceGamesRuntime plugin;
    private final File file;
    private final Map<String, Arena> arenas = new LinkedHashMap<>();
    private boolean healthy = true;
    private static final long MAX_ARENAS_FILE_BYTES = 8L * 1024L * 1024L;
    private final Map<UUID, Location> pos1 = new HashMap<>();
    private final Map<UUID, Location> pos2 = new HashMap<>();

    public ArenaManager(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data/arenas.yml");
        load();
    }

    public void load() {
        arenas.clear();
        healthy = true;
        if (!file.exists()) return;
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_ARENAS_FILE_BYTES) {
            healthy = false;
            plugin.blockRecovery("data/arenas.yml está vacío, no es un archivo o supera 8 MiB; se conserva sin modificar");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            healthy = false;
            plugin.blockRecovery("data/arenas.yml está corrupto; se conserva para recuperación manual: " + ex.getMessage());
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("arenas");
        if (root == null) {
            healthy = false;
            plugin.blockRecovery("data/arenas.yml no contiene la sección arenas; se conserva sin modificar");
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(key);
            if (!SafetyRules.validArenaName(key) || s == null) {
                healthy = false;
                plugin.blockRecovery("data/arenas.yml contiene una arena con nombre o estructura inválidos: '" + key
                        + "'. Se conserva el archivo y se bloquea su sobrescritura.");
                continue;
            }
            try {
                arenas.put(key, Arena.load(key, s));
            } catch (RuntimeException ex) {
                healthy = false;
                plugin.blockRecovery("No se pudo leer la arena '" + key + "' en data/arenas.yml: " + ex.getMessage());
            }
        }
    }

    public void save() {
        if (!healthy) {
            plugin.getLogger().severe("No se guardan arenas: data/arenas.yml no superó la validación de lectura.");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        ConfigurationSection root = yaml.createSection("arenas");
        for (Arena a : arenas.values()) {
            a.save(root.createSection(a.name()));
        }
        try {
            if (plugin.getConfig().getBoolean("backups.enabled", true)) {
                Backups.snapshot(file, new File(plugin.getDataFolder(), "backups"),
                        plugin.getConfig().getInt("backups.keep", 10));
            }
            file.getParentFile().mkdirs();
            // Escritura segura: temporal -> verificar que se lee -> reemplazar el original
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            yaml.save(tmp);
            if (tmp.length() <= 0 || tmp.length() > MAX_ARENAS_FILE_BYTES) {
                tmp.delete();
                throw new IOException("arenas.yml supera el límite de 8 MiB");
            }
            YamlConfiguration check = new YamlConfiguration();
            check.load(tmp);
            if (!arenas.isEmpty() && check.getConfigurationSection("arenas") == null) {
                throw new IOException("el archivo temporal no es válido");
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            plugin.getLogger().severe("NO se guardaron las arenas (el archivo anterior se conserva): " + ex.getMessage());
        }
    }

    /** Rechaza límites cargados desde YAML que puedan provocar coordenadas inválidas o desbordar los bucles de bloques. */
    private static boolean validBounds(org.bukkit.util.BoundingBox b, org.bukkit.World world) {
        if (b == null || world == null) return false;
        double minX = b.getMinX(), minY = b.getMinY(), minZ = b.getMinZ();
        double maxX = b.getMaxX(), maxY = b.getMaxY(), maxZ = b.getMaxZ();
        return Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ)
                && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ)
                && minX >= Integer.MIN_VALUE && minZ >= Integer.MIN_VALUE
                && maxX <= Integer.MAX_VALUE && maxZ <= Integer.MAX_VALUE
                && minY >= world.getMinHeight() && maxY <= world.getMaxHeight()
                && maxX > minX && maxY > minY && maxZ > minZ;
    }

    /** Lo que impide abrir la arena. Lista vacía = lista para jugar. */
    public List<String> problems(Arena a) {
        List<String> out = new ArrayList<>(a.problems());
        YamlConfiguration game = plugin.games().config(a.gameId());
        if (game == null) {
            out.add("game");
            return out;
        }
        int min = game.getInt("min-players", 2);
        boolean hasBounds = !out.contains("boundaries");
        boolean worldLoaded = a.world() != null && org.bukkit.Bukkit.getWorld(a.world()) != null;
        if (hasBounds) {
            org.bukkit.util.BoundingBox bounds = a.bounds();
            org.bukkit.World boundsWorld = worldLoaded ? org.bukkit.Bukkit.getWorld(a.world()) : null;
            if (!validBounds(bounds, boundsWorld)) {
                out.add("outside");
                hasBounds = false;
            }
        }

        if (min > a.maxPlayers()) out.add("players");
        if (!game.getBoolean("enabled", true)) out.add("game");
        if (!plugin.games().validate(a.gameId()).isEmpty()) out.add("config");
        if (game.getBoolean("reset-map", false) && !plugin.maps().valid(a)) out.add("snapshot");
        if (a.world() != null && !worldLoaded) out.add("world");

        List<String> allowed = plugin.getConfig().getStringList("events.allowed-worlds");
        if (!allowed.isEmpty() && a.world() != null && !allowed.contains(a.world())) out.add("world-not-allowed");

        if (a.spawns().size() < min) out.add("spawns-few");
        boolean outside = false;
        if (a.exit() != null && (a.exit().getWorld() == null
                || (a.world() == null || !a.world().equals(a.exit().getWorld().getName()))
                || (hasBounds && !a.contains(a.exit())))) outside = true;
        for (Location point : a.spawns()) {
            if (point.getWorld() == null || (a.world() == null || !a.world().equals(point.getWorld().getName()))
                    || (hasBounds && !a.contains(point))) outside = true;
        }
        for (Location point : a.checkpoints()) {
            if (point.getWorld() == null || a.world() == null || !a.world().equals(point.getWorld().getName())
                    || (hasBounds && !a.contains(point))) outside = true;
        }
        if (outside && !out.contains("outside")) out.add("outside");

        for (Arena.Warp w : a.warps()) {
            if (w.from().getWorld() == null || w.to().getWorld() == null
                    || (a.world() == null || !a.world().equals(w.from().getWorld().getName()))
                    || (hasBounds && !a.contains(w.from()))
                    || !Double.isFinite(w.to().getX()) || !Double.isFinite(w.to().getY())
                    || !Double.isFinite(w.to().getZ())
                    || org.bukkit.Bukkit.getWorld(w.to().getWorld().getName()) == null) {
                out.add("warp");
                break;
            }
        }
        if (hasBounds) {
            for (Arena other : arenas.values()) {
                if (other == a || other.bounds() == null || other.world() == null
                        || a.world() == null || !a.world().equals(other.world())) continue;
                if (a.bounds().overlaps(other.bounds())) {
                    out.add("overlap");
                    break;
                }
            }
        }

        if (hasBounds && worldLoaded && List.of("tntrun", "spleef", "blockparty").contains(a.gameId())) {
            double width = Math.ceil(a.bounds().getWidthX());
            double depth = Math.ceil(a.bounds().getWidthZ());
            long floorArea;
            try {
                if (!Double.isFinite(width) || !Double.isFinite(depth) || width < 1 || depth < 1) {
                    floorArea = Long.MAX_VALUE;
                } else {
                    floorArea = Math.multiplyExact((long) width, (long) depth);
                }
            } catch (ArithmeticException ex) {
                floorArea = Long.MAX_VALUE;
            }
            int maxFloorArea = Math.max(1, Math.min(300000, plugin.getConfig().getInt("maps.max-blocks", 300000)));
            if (floorArea > maxFloorArea) {
                out.add("bounds-too-large");
            } else {
                org.bukkit.Material want = "spleef".equals(a.gameId())
                        ? org.bukkit.Material.matchMaterial(game.getString("block-material", "")) : null;
                boolean floor = false;
                org.bukkit.World floorWorld = org.bukkit.Bukkit.getWorld(a.world());
                int y = a.floorY();
                for (int x = (int) Math.floor(a.bounds().getMinX()); x < a.bounds().getMaxX() && !floor; x++) {
                    for (int z = (int) Math.floor(a.bounds().getMinZ()); z < a.bounds().getMaxZ(); z++) {
                        org.bukkit.Material material = floorWorld.getBlockAt(x, y, z).getType();
                        if (material.isSolid() && (want == null || material == want)) {
                            floor = true;
                            break;
                        }
                    }
                }
                if (!floor) out.add("floor");
            }
        }
        if ("spleef".equals(a.gameId())) {
            org.bukkit.Material floorMat = org.bukkit.Material.matchMaterial(game.getString("block-material", ""));
            if (floorMat != null && a.hazardMaterials().contains(floorMat)) out.add("hazard-floor");
        }
        return out;
    }

    public boolean isHealthy() { return healthy; }

    public Arena get(String name) { return arenas.get(name); }
    public Collection<Arena> all() { return arenas.values(); }

    public boolean create(String name, String gameId) {
        if (!SafetyRules.validArenaName(name) || arenas.containsKey(name)) return false;
        arenas.put(name, new Arena(name, gameId));
        save();
        return true;
    }

    public boolean delete(String name) {
        Arena removed = arenas.remove(name);
        if (removed == null) return false;
        plugin.maps().delete(name);
        save();
        return true;
    }

    public List<Arena> availableFor(String gameId) {
        List<Arena> out = new ArrayList<>();
        if (!plugin.isRecoveryReady()) return out;
        for (Arena a : arenas.values()) {
            if (a.gameId().equals(gameId) && a.isAvailable() && problems(a).isEmpty()) out.add(a);
        }
        return out;
    }

    public Arena anyContaining(Location loc) {
        for (Arena a : arenas.values()) {
            if (a.contains(loc)) return a;
        }
        return null;
    }

    public void setPos1(UUID id, Location loc) { pos1.put(id, loc.clone()); }
    public void setPos2(UUID id, Location loc) { pos2.put(id, loc.clone()); }
    public Location pos1(UUID id) { return pos1.get(id); }
    public Location pos2(UUID id) { return pos2.get(id); }
}

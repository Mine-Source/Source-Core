package dev.sourcecore.games.arena;

import org.bukkit.Material;
import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Arena de juego: límites, lobby, spawns, meta y checkpoints. */
public final class Arena {

    private final String name;
    private String gameId;
    private String world;
    private boolean enabled = true;
    private boolean busy;
    private int maxPlayers = 16;
    private Location exit;
    private final List<Location> spawns = new ArrayList<>();
    private final List<Location> checkpoints = new ArrayList<>();
    private BoundingBox bounds;
    private final List<Warp> warps = new ArrayList<>();
    private long bestMillis;
    private int durationSeconds;
    private boolean dirty;
    private boolean resetting;
    private final Set<Material> hazardMaterials = EnumSet.noneOf(Material.class);
    private final List<Location> hazardPoints = new ArrayList<>();
    private String bestPlayer = "";

    /** Teletransporte: al pisar cerca de 'from' el jugador aparece en 'to'. */
    public record Warp(Location from, Location to, double radius) {}

    public Arena(String name, String gameId) {
        this.name = name;
        this.gameId = gameId;
    }

    public String name() { return name; }
    public String gameId() { return gameId; }
    public void setGameId(String gameId) { this.gameId = gameId; }
    public String world() { return world; }
    public boolean enabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean busy() { return busy; }
    public void setBusy(boolean busy) { this.busy = busy; }
    public int maxPlayers() { return maxPlayers; }
    public void setMaxPlayers(int maxPlayers) { this.maxPlayers = Math.max(1, maxPlayers); }
    public Location exit() { return exit; }
    public List<Location> spawns() { return spawns; }
    public List<Location> checkpoints() { return checkpoints; }

    public void setExit(Location loc) { touchWorld(loc); exit = loc.clone(); }
    public void addSpawn(Location loc) { touchWorld(loc); spawns.add(loc.clone()); }
    public void clearSpawns() { spawns.clear(); }
    public void addCheckpoint(Location loc) { touchWorld(loc); checkpoints.add(loc.clone()); }
    public void clearCheckpoints() { checkpoints.clear(); }

    public List<Warp> warps() { return warps; }

    public void addWarp(Location from, Location to) {
        touchWorld(from);
        if (to == null || to.getWorld() == null
                || !Double.isFinite(to.getX()) || !Double.isFinite(to.getY()) || !Double.isFinite(to.getZ())) {
            throw new IllegalArgumentException("El destino del warp debe ser una ubicación válida en un mundo cargado.");
        }
        warps.add(new Warp(from.clone(), to.clone(), 1.0));
    }

    public void clearWarps() { warps.clear(); }

    /** Bloques peligrosos por material (todos los de ese tipo dentro de la arena). */
    public Set<Material> hazardMaterials() { return hazardMaterials; }

    /** Bloques peligrosos por punto concreto. */
    public List<Location> hazardPoints() { return hazardPoints; }

    public void addHazardMaterial(Material m) { hazardMaterials.add(m); }

    public void clearHazardMaterials() { hazardMaterials.clear(); }

    public void addHazardPoint(Location loc) {
        touchWorld(loc);
        hazardPoints.add(loc.toBlockLocation());
    }

    public void clearHazardPoints() { hazardPoints.clear(); }

    /** True si el bloque es peligroso (por material o por punto). */
    public boolean isHazard(Block b) {
        if (hazardMaterials.contains(b.getType())) return true;
        if (hazardPoints.isEmpty()) return false;
        for (Location p : hazardPoints) {
            if (p.getBlockX() == b.getX() && p.getBlockY() == b.getY() && p.getBlockZ() == b.getZ()
                    && p.getWorld() != null && p.getWorld().equals(b.getWorld())) {
                return true;
            }
        }
        return false;
    }

    /** Duración propia de la arena en segundos (0 = la del minijuego). */
    public int durationSeconds() { return durationSeconds; }

    /** Región de la arena (límites). Null si no están definidos. */
    public BoundingBox bounds() { return bounds; }

    /** True si la partida cambió el mapa y aún no se regeneró (sobrevive a reinicios). */
    public boolean dirty() { return dirty; }
    public void setDirty(boolean dirty) { this.dirty = dirty; }

    /** True mientras el mapa se está regenerando. */
    public boolean resetting() { return resetting; }
    public void setResetting(boolean resetting) { this.resetting = resetting; }

    public void setDurationSeconds(int seconds) { this.durationSeconds = seconds <= 0 ? 0 : Math.max(30, Math.min(7200, seconds)); }

    /** Récord de tiempo en milisegundos (0 = sin récord). */
    public long bestMillis() { return bestMillis; }

    public String bestPlayer() { return bestPlayer; }

    /** Guarda el tiempo si es mejor que el récord actual. */
    public boolean offerRecord(String player, long millis) {
        if (millis <= 0 || (bestMillis > 0 && millis >= bestMillis)) return false;
        bestMillis = millis;
        bestPlayer = player;
        return true;
    }

    /** Límites con dos esquinas (ambas incluidas). El límite máximo se extiende un bloque. */
    public void setBounds(Location a, Location b) {
        if (a == null || b == null || a.getWorld() == null || b.getWorld() == null
                || !a.getWorld().equals(b.getWorld())) {
            throw new IllegalArgumentException("Los dos límites deben estar en el mismo mundo.");
        }
        if (!Double.isFinite(a.getX()) || !Double.isFinite(a.getY()) || !Double.isFinite(a.getZ())
                || !Double.isFinite(b.getX()) || !Double.isFinite(b.getY()) || !Double.isFinite(b.getZ())) {
            throw new IllegalArgumentException("Las coordenadas de los límites deben ser finitas.");
        }
        // El nuevo par de límites define el mundo de la arena; los puntos antiguos
        // de otros mundos quedarán marcados como inválidos por ArenaManager.problems().
        world = a.getWorld().getName();
        Vector min = new Vector(
                Math.floor(Math.min(a.getX(), b.getX())),
                Math.floor(Math.min(a.getY(), b.getY())),
                Math.floor(Math.min(a.getZ(), b.getZ())));
        Vector max = new Vector(
                Math.floor(Math.max(a.getX(), b.getX())) + 1,
                Math.floor(Math.max(a.getY(), b.getY())) + 1,
                Math.floor(Math.max(a.getZ(), b.getZ())) + 1);
        bounds = BoundingBox.of(min, max);
    }

    private void touchWorld(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            throw new IllegalArgumentException("La ubicación debe pertenecer a un mundo cargado.");
        }
        String locationWorld = loc.getWorld().getName();
        if (world == null) world = locationWorld;
        else if (!world.equals(locationWorld)) {
            throw new IllegalArgumentException("Todos los puntos de un arena deben pertenecer al mismo mundo.");
        }
    }

    /** Minijuegos que necesitan una meta o zona de aterrizaje. */
    public static boolean needsExit(String gameId) {
        return "parkour".equals(gameId) || "dropper".equals(gameId);
    }

    /** Lo que falta para poder jugar esta arena. Lista vacía = lista. */
    public List<String> problems() {
        List<String> out = new ArrayList<>();
        if (world == null || bounds == null) out.add("boundaries");
        if (spawns.isEmpty()) out.add("spawns");
        if (needsExit(gameId) && exit == null) out.add("exit");
        return out;
    }

    public boolean isReady() {
        return problems().isEmpty();
    }

    public boolean isAvailable() {
        return enabled && !busy && !dirty && !resetting && isReady();
    }

    /** Spawn número index (0 based). Sin posiciones repetidas: pedir un spawn inexistente es un error. */
    public Location spawn(int index) {
        if (index < 0 || index >= spawns.size()) {
            throw new IllegalStateException("La arena " + name + " no tiene el spawn " + index + " (hay " + spawns.size() + ").");
        }
        return spawns.get(index).clone();
    }

    public Location randomSpawn() {
        return spawns.get(ThreadLocalRandom.current().nextInt(spawns.size())).clone();
    }

    /** True si se puede colocar un punto aquí: sin límites todavía, cualquier punto; con límites, solo dentro. */
    public boolean canPlace(Location loc) {
        return loc != null && loc.getWorld() != null
                && (world == null || world.equals(loc.getWorld().getName()))
                && (bounds == null || contains(loc));
    }

    public boolean contains(Location loc) {
        return bounds != null && loc.getWorld() != null && loc.getWorld().getName().equals(world)
                && bounds.contains(loc.getX(), loc.getY(), loc.getZ());
    }

    public int floorY() {
        return bounds == null ? 0 : (int) Math.floor(bounds.getMinY());
    }

    public void save(ConfigurationSection s) {
        s.set("game", gameId);
        s.set("world", world);
        s.set("enabled", enabled);
        s.set("max-players", maxPlayers);
        s.set("exit", exit);
        s.set("spawns", new ArrayList<>(spawns));
        s.set("checkpoints", new ArrayList<>(checkpoints));
        List<java.util.Map<String, Object>> saved = new ArrayList<>();
        for (Warp w : warps) saved.add(java.util.Map.of("from", w.from(), "to", w.to()));
        s.set("warps", saved);
        s.set("best-millis", bestMillis);
        s.set("duration-seconds", durationSeconds);
        s.set("map-dirty", dirty);
        List<String> mats = new ArrayList<>();
        for (Material m : hazardMaterials) mats.add(m.name());
        s.set("hazard-materials", mats);
        s.set("hazard-points", new ArrayList<>(hazardPoints));
        s.set("best-player", bestPlayer);
        if (bounds != null) {
            s.set("bounds-min", bounds.getMin());
            s.set("bounds-max", bounds.getMax());
        }
    }

    public static Arena load(String name, ConfigurationSection s) {
        Arena a = new Arena(name, s.getString("game", "sumo"));
        a.world = s.getString("world");
        a.enabled = s.getBoolean("enabled", true);
        a.maxPlayers = s.getInt("max-players", 16);
        a.exit = (Location) s.get("exit");
        for (Object o : s.getList("spawns", List.of())) {
            if (o instanceof Location l) a.spawns.add(l);
        }
        for (Object o : s.getList("checkpoints", List.of())) {
            if (o instanceof Location l) a.checkpoints.add(l);
        }
        for (Object o : s.getList("warps", List.of())) {
            if (o instanceof java.util.Map<?, ?> m && m.get("from") instanceof Location f && m.get("to") instanceof Location t) {
                a.warps.add(new Warp(f, t, 1.0));
            }
        }
        a.durationSeconds = s.getInt("duration-seconds", 0);
        a.dirty = s.getBoolean("map-dirty", false);
        for (String m : s.getStringList("hazard-materials")) {
            Material mat = Material.matchMaterial(m);
            if (mat != null) a.hazardMaterials.add(mat);
        }
        for (Object o : s.getList("hazard-points", List.of())) {
            if (o instanceof Location l) a.hazardPoints.add(l);
        }
        a.bestMillis = s.contains("best-millis") ? s.getLong("best-millis") : s.getInt("best-seconds", 0) * 1000L;
        a.bestPlayer = s.getString("best-player", "");
        Vector min = s.getVector("bounds-min");
        Vector max = s.getVector("bounds-max");
        if (min != null && max != null) a.bounds = BoundingBox.of(min, max);
        return a;
    }
}

package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Mapas regenerables. Guardar: copia cada bloque de la región de la arena (máximos exclusivos, comprimido por tramos
 * de bloques iguales) en data/maps/<arena>.map, con una firma de la región en <arena>.sig.
 * Restaurar: vuelve a poner los bloques por tramos de ticks (maps.restore-per-tick) para no
 * provocar lag. Un mapa no vale si la región o el mundo cambiaron desde que se guardó.
 */
public final class MapService {

    /** Resultado de guardar: ok, o la clave del error con sus datos. */
    public record SaveResult(boolean ok, String error, int blocks, int max) {}

    private record Header(String world, int minX, int minY, int minZ, int sx, int sy, int sz) {}

    private record Loaded(Header header, BlockData[] palette, int[] runs) {}

    private static final int MAX_WAIT_TICKS = 20 * 60 * 5;
    private static final long MAX_MAP_FILE_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_BLOCK_DATA_UTF_BYTES = 512;
    private static final int MAX_PALETTE_ENTRIES = 16384;

    private final SourceGamesRuntime plugin;
    private final File dir;

    public MapService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "data/maps");
    }

    private File mapFile(String name) { return new File(dir, name + ".map"); }
    private File sigFile(String name) { return new File(dir, name + ".sig"); }

    /** Región de la arena: minX, minY, minZ y dimensiones; el máximo de BoundingBox es exclusivo. */
    private static int[] region(BoundingBox b) {
        if (b == null) throw new IllegalArgumentException("límites de arena ausentes");
        int minX = floorToInt(b.getMinX());
        int minY = floorToInt(b.getMinY());
        int minZ = floorToInt(b.getMinZ());
        // BoundingBox usa máximos exclusivos. Restar uno evita capturar/restaurar un bloque
        // fuera de la selección administrativa en cada eje.
        int maxX = lastBlockBefore(b.getMaxX());
        int maxY = lastBlockBefore(b.getMaxY());
        int maxZ = lastBlockBefore(b.getMaxZ());
        long sx = (long) maxX - minX + 1L;
        long sy = (long) maxY - minY + 1L;
        long sz = (long) maxZ - minZ + 1L;
        if (sx < 1 || sy < 1 || sz < 1 || sx > Integer.MAX_VALUE
                || sy > Integer.MAX_VALUE || sz > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("dimensiones de arena inválidas");
        }
        return new int[]{minX, minY, minZ, (int) sx, (int) sy, (int) sz};
    }

    private static int floorToInt(double value) {
        if (!Double.isFinite(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("coordenada de arena fuera de rango");
        }
        return (int) Math.floor(value);
    }

    private static int lastBlockBefore(double exclusiveMax) {
        if (!Double.isFinite(exclusiveMax)
                || exclusiveMax <= Integer.MIN_VALUE
                || exclusiveMax > (double) Integer.MAX_VALUE + 1.0) {
            throw new IllegalArgumentException("límite máximo de arena fuera de rango");
        }
        return Math.toIntExact((long) Math.ceil(exclusiveMax) - 1L);
    }

    private static long volume(int sx, int sy, int sz) {
        return Math.multiplyExact(Math.multiplyExact((long) sx, sy), sz);
    }

    private static String signature(Arena a) {
        int[] v = region(a.bounds());
        return a.world() + ":" + v[0] + "," + v[1] + "," + v[2] + ":" + v[3] + "," + v[4] + "," + v[5];
    }

    /** Guarda el mapa actual de la arena. */
    public synchronized SaveResult save(Arena a) {
        if (a.bounds() == null || a.world() == null) {
            return new SaveResult(false, "admin.arena.map-no-bounds", 0, 0);
        }
        World w = Bukkit.getWorld(a.world());
        if (w == null) return new SaveResult(false, "admin.arena.map-io", 0, 0);

        int[] v;
        long volume;
        try {
            v = region(a.bounds());
            volume = volume(v[3], v[4], v[5]);
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return new SaveResult(false, "admin.arena.map-io", 0, 0);
        }
        if (v[3] < 1 || v[4] < 1 || v[5] < 1
                || v[1] < w.getMinHeight() || (long) v[1] + v[4] > w.getMaxHeight()) {
            return new SaveResult(false, "admin.arena.map-io", 0, 0);
        }
        int max = Math.max(1000, Math.min(300000, plugin.getConfig().getInt("maps.max-blocks", 300000)));
        if (volume > max) {
            return new SaveResult(false, "admin.arena.map-too-big",
                    (int) Math.min(volume, Integer.MAX_VALUE), max);
        }

        Map<String, Integer> index = new HashMap<>();
        List<String> palette = new ArrayList<>();
        List<Integer> runs = new ArrayList<>();
        int last = -1;
        int count = 0;
        for (long i = 0; i < volume; i++) {
            int x = v[0] + (int) (i % v[3]);
            int z = v[2] + (int) ((i / v[3]) % v[5]);
            int y = v[1] + (int) (i / ((long) v[3] * v[5]));
            String data = w.getBlockAt(x, y, z).getBlockData().getAsString();
            if (data.length() > MAX_BLOCK_DATA_UTF_BYTES) {
                return new SaveResult(false, "admin.arena.map-io", (int) i, max);
            }
            Integer idx = index.get(data);
            if (idx == null) {
                if (palette.size() >= MAX_PALETTE_ENTRIES) {
                    return new SaveResult(false, "admin.arena.map-io", 0, max);
                }
                idx = palette.size();
                palette.add(data);
                index.put(data, idx);
            }
            if (idx == last) {
                count++;
            } else {
                if (last >= 0) {
                    runs.add(last);
                    runs.add(count);
                }
                last = idx;
                count = 1;
            }
        }
        if (last >= 0) {
            runs.add(last);
            runs.add(count);
        }

        try {
            dir.mkdirs();
            File tmp = new File(dir, a.name() + ".map.tmp");
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new FileOutputStream(tmp)))) {
                out.writeUTF(a.world());
                for (int n : v) out.writeInt(n);
                out.writeInt(palette.size());
                for (String s : palette) out.writeUTF(s);
                out.writeInt(runs.size() / 2);
                for (int r : runs) out.writeInt(r);
            }
            if (tmp.length() <= 0 || tmp.length() > MAX_MAP_FILE_BYTES) {
                tmp.delete();
                return new SaveResult(false, "admin.arena.map-too-big", (int) Math.min(volume, Integer.MAX_VALUE), max);
            }
            moveReplace(tmp, mapFile(a.name()));
            File sigTmp = new File(dir, a.name() + ".sig.tmp");
            Files.writeString(sigTmp.toPath(), signature(a), StandardCharsets.UTF_8);
            moveReplace(sigTmp, sigFile(a.name()));
        } catch (IOException ex) {
            plugin.getLogger().severe("No se pudo guardar el mapa de " + a.name() + ": " + ex.getMessage());
            return new SaveResult(false, "admin.arena.map-io", 0, 0);
        }
        return new SaveResult(true, null, (int) volume, max);
    }

    private static void moveReplace(File source, File target) throws IOException {
        try {
            Files.move(source.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** True si hay un mapa guardado y coincide con la región y el mundo actuales de la arena. */
    public boolean valid(Arena a) {
        if (a.bounds() == null || a.world() == null) return false;
        File map = mapFile(a.name());
        File sig = sigFile(a.name());
        if (!map.isFile() || map.length() <= 0 || map.length() > MAX_MAP_FILE_BYTES
                || !sig.isFile() || sig.length() <= 0 || sig.length() > 1024) return false;
        try {
            return signature(a).equals(Files.readString(sig.toPath(), StandardCharsets.UTF_8).trim());
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    public void delete(String name) {
        mapFile(name).delete();
        sigFile(name).delete();
    }

    /**
     * Regenera el mapa de la arena. La arena queda ocupada hasta terminar. Si el guardado no se
     * puede leer, la arena queda sin usar y el problema aparece en Verificar arena.
     * instant = true (al apagar el servidor) restaura todo de una vez.
     */
    public void restore(Arena a, boolean instant, Runnable after) {
        a.setBusy(true);
        a.setResetting(true);
        if (a.bounds() == null || a.world() == null) {
            finish(a, false, after);
            return;
        }
        Loaded loaded = load(a);
        if (loaded == null) {
            finish(a, false, after);
            return;
        }
        new Restorer(a, loaded, instant, after).start();
    }

    private void finish(Arena a, boolean ok, Runnable after) {
        if (ok) {
            a.setDirty(false);
            a.setResetting(false);
            a.setBusy(false);
        } else {
            // Nunca liberar una arena cuyo mundo pudo quedar parcialmente modificado.
            a.setDirty(true);
            a.setResetting(true);
            a.setBusy(true);
            plugin.getLogger().severe("El mapa de " + a.name()
                    + " no se pudo regenerar. La arena queda bloqueada para evitar nuevas partidas.");
        }
        plugin.arenas().save();
        if (after != null) after.run();
    }

    private Loaded load(Arena arena) {
        String name = arena.name();
        File f = mapFile(name);
        if (!f.isFile()) return null;
        if (f.length() <= 0 || f.length() > MAX_MAP_FILE_BYTES) {
            plugin.getLogger().severe("Snapshot de mapa fuera del tamaño permitido: " + name);
            return null;
        }
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new FileInputStream(f)))) {
            String world = readBoundedUtf(in, 256);
            Header h = new Header(world, in.readInt(), in.readInt(), in.readInt(),
                    in.readInt(), in.readInt(), in.readInt());

            // El archivo debe describir exactamente la región configurada. No aceptar tamaños
            // arbitrarios: evita asignaciones enormes y restauraciones fuera de la arena.
            int[] expected = region(arena.bounds());
            if (!world.equals(arena.world()) || h.sx() != expected[3] || h.sy() != expected[4]
                    || h.sz() != expected[5] || h.minX() != expected[0]
                    || h.minY() != expected[1] || h.minZ() != expected[2]) {
                throw new IOException("el encabezado no coincide con la arena actual");
            }
            long volume;
            try {
                volume = volume(h.sx(), h.sy(), h.sz());
            } catch (ArithmeticException ex) {
                throw new IOException("volumen del mapa desbordado", ex);
            }
            int maxBlocks = Math.max(1000, Math.min(300000, plugin.getConfig().getInt("maps.max-blocks", 300000)));
            World targetWorld = Bukkit.getWorld(world);
            if (h.sx() < 1 || h.sy() < 1 || h.sz() < 1 || volume < 1 || volume > maxBlocks
                    || (targetWorld != null && (h.minY() < targetWorld.getMinHeight()
                    || (long) h.minY() + h.sy() > targetWorld.getMaxHeight()))) {
                throw new IOException("dimensiones fuera de límites: " + volume);
            }

            int paletteSize = in.readInt();
            if (paletteSize < 1 || paletteSize > Math.min(volume, MAX_PALETTE_ENTRIES)) {
                throw new IOException("tamaño de paleta inválido: " + paletteSize);
            }
            BlockData[] palette = new BlockData[paletteSize];
            for (int i = 0; i < paletteSize; i++) {
                palette[i] = Bukkit.createBlockData(readBoundedUtf(in, MAX_BLOCK_DATA_UTF_BYTES));
            }

            int runCount = in.readInt();
            if (runCount < 1 || runCount > volume) {
                throw new IOException("cantidad de tramos inválida: " + runCount);
            }
            int[] runs = new int[Math.multiplyExact(runCount, 2)];
            long restored = 0;
            for (int i = 0; i < runCount; i++) {
                int paletteIndex = in.readInt();
                int count = in.readInt();
                if (paletteIndex < 0 || paletteIndex >= paletteSize || count < 1) {
                    throw new IOException("tramo inválido en índice " + i);
                }
                restored += count;
                if (restored > volume) throw new IOException("los tramos exceden el volumen del mapa");
                runs[i * 2] = paletteIndex;
                runs[i * 2 + 1] = count;
            }
            if (restored != volume || in.read() != -1) {
                throw new IOException("longitud de mapa inconsistente o datos sobrantes");
            }
            return new Loaded(h, palette, runs);
        } catch (IOException | IllegalArgumentException | ArithmeticException ex) {
            plugin.getLogger().severe("Mapa dañado o ilegible: " + name + " (" + ex.getMessage() + ")");
            return null;
        }
    }

    /** Lee UTF modificado con límite antes de reservar memoria a partir del tamaño del archivo. */
    private static String readBoundedUtf(DataInputStream in, int maxBytes) throws IOException {
        int length = in.readUnsignedShort();
        if (length > maxBytes) throw new IOException("campo UTF demasiado grande: " + length);
        byte[] encoded = new byte[length + 2];
        encoded[0] = (byte) (length >>> 8);
        encoded[1] = (byte) length;
        in.readFully(encoded, 2, length);
        try (DataInputStream bounded = new DataInputStream(new ByteArrayInputStream(encoded))) {
            return bounded.readUTF();
        }
    }

    /** Restaura por tramos, un bloque por posición de la región, en el mismo orden en que se guardó. */
    private final class Restorer implements Runnable {
        private final Arena arena;
        private final Loaded loaded;
        private final boolean instant;
        private final Runnable after;
        private int run;
        private int inRun;
        private long index;
        private int waited;
        private BukkitTask task;

        Restorer(Arena arena, Loaded loaded, boolean instant, Runnable after) {
            this.arena = arena;
            this.loaded = loaded;
            this.instant = instant;
            this.after = after;
        }

        void start() {
            if (instant) {
                World w = Bukkit.getWorld(loaded.header().world());
                boolean done = w != null && compatibleWorld(w) && step(w, Integer.MAX_VALUE);
                finish(arena, done, after);
                return;
            }
            task = Bukkit.getScheduler().runTaskTimer(plugin.core(), this, 1L, 1L);
        }

        @Override
        public void run() {
            World w = Bukkit.getWorld(loaded.header().world());
            if (w == null) {
                if (++waited > MAX_WAIT_TICKS) {
                    task.cancel();
                    finish(arena, false, after);
                }
                return;
            }
            if (!compatibleWorld(w)) {
                task.cancel();
                finish(arena, false, after);
                return;
            }
            int budget = Math.max(100, Math.min(10000, plugin.getConfig().getInt("maps.restore-per-tick", 5000)));
            if (step(w, budget)) {
                task.cancel();
                finish(arena, true, after);
            }
        }

        private boolean compatibleWorld(World world) {
            Header h = loaded.header();
            return h.minY() >= world.getMinHeight()
                    && (long) h.minY() + h.sy() <= world.getMaxHeight();
        }

        /** Aplica hasta 'budget' bloques. Devuelve true cuando la región está completa. */
        boolean step(World w, int budget) {
            Header h = loaded.header();
            int[] runs = loaded.runs();
            BlockData[] palette = loaded.palette();
            while (budget > 0 && run * 2 < runs.length) {
                int count = runs[run * 2 + 1];
                BlockData data = palette[runs[run * 2]];
                while (inRun < count && budget > 0) {
                    long i = index;
                    int x = h.minX() + (int) (i % h.sx());
                    int z = h.minZ() + (int) ((i / h.sx()) % h.sz());
                    int y = h.minY() + (int) (i / ((long) h.sx() * h.sz()));
                    w.getBlockAt(x, y, z).setBlockData(data, false);
                    index++;
                    inRun++;
                    budget--;
                }
                if (inRun >= count) {
                    run++;
                    inRun = 0;
                }
            }
            return run * 2 >= runs.length;
        }
    }
}

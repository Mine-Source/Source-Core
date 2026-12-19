package dev.sourcecore.admin;

import dev.sourcecore.SourceCorePlugin;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Read-only CoreProtect public API v13 adapter. No CoreProtect classes are linked or bundled. */
public final class CoreProtectService {
    public static final int WINDOW_SECONDS = 30 * 24 * 60 * 60;
    private static final int PER_CATEGORY_LIMIT = 100;
    private static final int MAX_HISTORICAL_NAMES = 16;

    public record Activity(long timestamp, String actor, String action, String object, int amount,
                           String world, int x, int y, int z, boolean rolledBack) {
        public String date() {
            return Instant.ofEpochMilli(timestamp).toString().replace('T', ' ').replace("Z", " UTC");
        }
    }

    private final SourceCorePlugin plugin;
    private final Object api;
    private final Class<?> apiType;
    private final ClassLoader apiLoader;

    public CoreProtectService(SourceCorePlugin plugin, Object api, Class<?> apiType, ClassLoader apiLoader) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.api = java.util.Objects.requireNonNull(api, "api");
        this.apiType = java.util.Objects.requireNonNull(apiType, "apiType");
        this.apiLoader = java.util.Objects.requireNonNull(apiLoader, "apiLoader");
    }

    public CompletableFuture<List<Activity>> playerHistory(UUID playerUuid, String currentName) {
        CompletableFuture<List<Activity>> future = new CompletableFuture<>();
        String name = currentName == null ? "" : currentName.trim();
        if (playerUuid == null || !name.matches("[A-Za-z0-9_]{1,16}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Identidad de jugador inválida."));
        }
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (!plugin.isEnabled() || !(boolean) callApi("isEnabled", new Class<?>[0])
                        || (int) callApi("APIVersion", new Class<?>[0]) < 13) {
                    throw new IllegalStateException("CoreProtect API v13 no está disponible.");
                }
                List<?> usernameRows = list(callApi("usernameLookup",
                        new Class<?>[]{String.class, int.class}, playerUuid.toString(), WINDOW_SECONDS));
                LinkedHashSet<String> names = new LinkedHashSet<>();
                names.add(name);
                for (Object row : usernameRows) {
                    Object uuid = call(row, "getUuid");
                    Object historicalName = call(row, "getUsername");
                    if (uuid != null && playerUuid.toString().equalsIgnoreCase(uuid.toString())
                            && historicalName != null
                            && historicalName.toString().matches("[A-Za-z0-9_]{1,16}")) {
                        names.add(historicalName.toString());
                        if (names.size() >= MAX_HISTORICAL_NAMES) break;
                    }
                }
                Class<?> optionsType = Class.forName("net.coreprotect.api.LookupOptions", true, apiLoader);
                Object options = lookupOptions(List.copyOf(names), optionsType);
                Class<?>[] signature = new Class<?>[]{optionsType};
                List<Activity> rows = new ArrayList<>();
                append(rows, list(callApi("blockLookup", signature, options)), "block");
                append(rows, list(callApi("entityLookup", signature, options)), "entity");
                append(rows, list(callApi("containerLookup", signature, options)), "container");
                append(rows, list(callApi("itemLookup", signature, options)), "item");
                rows.sort(Comparator.comparingLong(Activity::timestamp).reversed());
                future.complete(List.copyOf(rows.subList(0, Math.min(rows.size(), 100))));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    private Object lookupOptions(List<String> names, Class<?> optionsType) throws ReflectiveOperationException {
        Method factory = optionsType.getMethod("builder");
        Object builder = factory.invoke(null);
        Class<?> builderType = factory.getReturnType();
        builderType.getMethod("users", List.class).invoke(builder, names);
        builderType.getMethod("time", int.class).invoke(builder, WINDOW_SECONDS);
        builderType.getMethod("limit", int.class, int.class).invoke(builder, 0, PER_CATEGORY_LIMIT);
        return builderType.getMethod("build").invoke(builder);
    }

    private void append(List<Activity> target, List<?> results, String category) throws ReflectiveOperationException {
        for (Object row : results) {
            Object material = category.equals("entity") ? call(row, "getEntityType") : call(row, "getType");
            Object amount = category.equals("block") || category.equals("entity") ? 1 : call(row, "getAmount");
            target.add(new Activity(
                    ((Number) call(row, "getTimestamp")).longValue(),
                    string(call(row, "getPlayer"), "desconocido"),
                    string(call(row, "getActionString"), category),
                    string(material, "desconocido " + category),
                    ((Number) amount).intValue(),
                    string(call(row, "worldName"), "mundo desconocido"),
                    ((Number) call(row, "getX")).intValue(),
                    ((Number) call(row, "getY")).intValue(),
                    ((Number) call(row, "getZ")).intValue(),
                    Boolean.TRUE.equals(call(row, "isRolledBack"))
            ));
        }
    }

    private Object callApi(String name, Class<?>[] parameters, Object... args) throws ReflectiveOperationException {
        return apiType.getMethod(name, parameters).invoke(api, args);
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        Method method = target.getClass().getMethod(name);
        method.trySetAccessible();
        return method.invoke(target);
    }

    private static List<?> list(Object value) {
        if (value instanceof List<?> rows) return rows;
        throw new IllegalStateException("CoreProtect no devolvió resultados de consulta válidos.");
    }

    private static String string(Object value, String fallback) {
        return value == null ? fallback : value.toString();
    }
}

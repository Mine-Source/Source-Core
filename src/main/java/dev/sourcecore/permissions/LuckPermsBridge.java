package dev.sourcecore.permissions;

import org.bukkit.Bukkit;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Optional LuckPerms adapter isolated behind reflection so SourceCore remains loadable when
 * LuckPerms is not installed. The adapter never shades or links LuckPerms classes at startup.
 */
public final class LuckPermsBridge {
    private final Object api;
    private final ClassLoader apiLoader;

    private LuckPermsBridge(Object api, ClassLoader apiLoader) {
        this.api = api;
        this.apiLoader = apiLoader;
    }

    public static Optional<LuckPermsBridge> detect() {
        var plugin = Bukkit.getPluginManager().getPlugin("LuckPerms");
        if (plugin == null || !plugin.isEnabled()) return Optional.empty();
        try {
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider", true,
                    plugin.getClass().getClassLoader());
            Object api = provider.getMethod("get").invoke(null);
            return Optional.of(new LuckPermsBridge(api, plugin.getClass().getClassLoader()));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    public boolean available() {
        var plugin = Bukkit.getPluginManager().getPlugin("LuckPerms");
        return plugin != null && plugin.isEnabled();
    }

    public List<String> groups() {
        Object manager = invoke(api, "getGroupManager");
        Object loaded = invoke(manager, "getLoadedGroups");
        if (!(loaded instanceof Collection<?> groups)) return List.of();
        List<String> names = new ArrayList<>();
        for (Object group : groups) names.add(String.valueOf(invoke(group, "getName")));
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(names);
    }

    public CompletableFuture<String> createGroup(String rawName) {
        String name = validateGroup(rawName);
        Object manager = invoke(api, "getGroupManager");
        return future(invoke(manager, "createAndLoadGroup", name)).thenCompose(group ->
                future(invoke(manager, "saveGroup", group)).thenApply(ignored ->
                        String.valueOf(invoke(group, "getName"))));
    }

    public CompletableFuture<Void> deleteGroup(String rawName) {
        String name = validateGroup(rawName);
        if ("default".equals(name)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("El grupo default no se puede eliminar."));
        }
        Object manager = invoke(api, "getGroupManager");
        return future(invoke(manager, "loadGroup", name)).thenCompose(found -> {
            Object group = optionalValue(found);
            if (group == null) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Ese grupo no existe."));
            return future(invoke(manager, "deleteGroup", group)).thenApply(ignored -> null);
        });
    }

    public CompletableFuture<List<PermissionEntry>> permissions(String rawGroup) {
        String name = validateGroup(rawGroup);
        Object manager = invoke(api, "getGroupManager");
        return future(invoke(manager, "loadGroup", name)).thenApply(found -> {
            Object group = optionalValue(found);
            if (group == null) throw new IllegalArgumentException("Ese grupo no existe.");
            Object rawNodes = invoke(group, "getNodes");
            if (!(rawNodes instanceof Collection<?> nodes)) return List.of();
            List<PermissionEntry> result = new ArrayList<>();
            for (Object node : nodes) {
                if (!isNodeType(node, "net.luckperms.api.node.types.PermissionNode")) continue;
                Object contexts = invoke(node, "getContexts");
                if (!Boolean.TRUE.equals(invoke(contexts, "isEmpty"))
                        || Boolean.TRUE.equals(invoke(node, "hasExpiry"))) continue;
                result.add(new PermissionEntry(String.valueOf(invoke(node, "getPermission")),
                        Boolean.TRUE.equals(invoke(node, "getValue"))));
            }
            result.sort(Comparator.comparing(PermissionEntry::permission, String.CASE_INSENSITIVE_ORDER));
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Void> setPermission(String rawGroup, String rawPermission, boolean value) {
        String groupName = validateGroup(rawGroup);
        String permission = validatePermission(rawPermission);
        Object manager = invoke(api, "getGroupManager");
        return future(invoke(manager, "loadGroup", groupName)).thenCompose(found -> {
            Object group = optionalValue(found);
            if (group == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Ese grupo no existe."));
            Object node = buildNode("net.luckperms.api.node.types.PermissionNode", permission, value);
            Object data = invoke(group, "data");
            invoke(data, "add", node);
            return future(invoke(manager, "saveGroup", group)).thenApply(ignored -> null);
        });
    }

    public CompletableFuture<Void> removePermission(String rawGroup, String rawPermission) {
        String groupName = validateGroup(rawGroup);
        String permission = validatePermission(rawPermission);
        Object manager = invoke(api, "getGroupManager");
        return future(invoke(manager, "loadGroup", groupName)).thenCompose(found -> {
            Object group = optionalValue(found);
            if (group == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Ese grupo no existe."));
            Object data = invoke(group, "data");
            invoke(data, "remove", buildNode("net.luckperms.api.node.types.PermissionNode", permission, true));
            invoke(data, "remove", buildNode("net.luckperms.api.node.types.PermissionNode", permission, false));
            return future(invoke(manager, "saveGroup", group)).thenApply(ignored -> null);
        });
    }

    public CompletableFuture<Void> setUserGroup(UUID player, String rawGroup, boolean add) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador inválido."));
        String group = validateGroup(rawGroup);
        Object groupManager = invoke(api, "getGroupManager");
        return future(invoke(groupManager, "loadGroup", group)).thenCompose(found -> {
            if (optionalValue(found) == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Ese grupo no existe."));
            }
            Object userManager = invoke(api, "getUserManager");
            Consumer<Object> update = user -> {
                Object data = invoke(user, "data");
                if (add) {
                    Object node = buildNode("net.luckperms.api.node.types.InheritanceNode", group);
                    invoke(data, "add", node);
                    return;
                }
                Object rawNodes = invoke(user, "getNodes");
                if (rawNodes instanceof Collection<?> nodes) {
                    List<Object> removals = new ArrayList<>();
                    for (Object node : nodes) {
                        if (isNodeType(node, "net.luckperms.api.node.types.InheritanceNode")
                                && group.equalsIgnoreCase(String.valueOf(invoke(node, "getGroupName")))) {
                            removals.add(node);
                        }
                    }
                    for (Object node : removals) invoke(data, "remove", node);
                }
            };
            return future(invoke(userManager, "modifyUser", player, update)).thenApply(ignored -> null);
        });
    }

    public CompletableFuture<List<String>> userGroups(UUID player) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador inválido."));
        Object manager = invoke(api, "getUserManager");
        return future(invoke(manager, "loadUser", player)).thenApply(user -> {
            Object rawNodes = invoke(user, "getNodes");
            if (!(rawNodes instanceof Collection<?> nodes)) return List.of();
            List<String> groups = new ArrayList<>();
            for (Object node : nodes) {
                if (isNodeType(node, "net.luckperms.api.node.types.InheritanceNode")) {
                    groups.add(String.valueOf(invoke(node, "getGroupName")));
                }
            }
            return groups.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        });
    }

    public record PermissionEntry(String permission, boolean value) { }

    private Object buildNode(String className, String value, Boolean flag) {
        try {
            Class<?> type = Class.forName(className, true, apiLoader);
            Object builder = type.getMethod("builder", String.class).invoke(null, value);
            if (flag != null) builder = invoke(builder, "value", flag);
            return invoke(builder, "build");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("LuckPerms node builder is unavailable.", failure);
        }
    }

    private boolean isNodeType(Object node, String typeName) {
        try {
            return Class.forName(typeName, true, apiLoader).isInstance(node);
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("LuckPerms node type is unavailable: " + typeName, failure);
        }
    }

    private static Object optionalValue(Object value) {
        if (!(value instanceof Optional<?> optional)) {
            throw new IllegalStateException("LuckPerms returned an unexpected optional value.");
        }
        return optional.orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static <T> CompletableFuture<T> future(Object value) {
        if (value instanceof CompletableFuture<?> future) return (CompletableFuture<T>) future;
        return CompletableFuture.failedFuture(new IllegalStateException("LuckPerms returned a non-future result."));
    }

    private static Object invoke(Object target, String methodName, Object... args) {
        if (target == null) throw new IllegalStateException("LuckPerms API object is unavailable.");
        Method selected = null;
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(methodName) || method.getParameterCount() != args.length) continue;
            Class<?>[] parameters = method.getParameterTypes();
            boolean compatible = true;
            for (int i = 0; i < parameters.length; i++) {
                if (args[i] == null) continue;
                Class<?> parameter = wrap(parameters[i]);
                if (!parameter.isAssignableFrom(args[i].getClass())) {
                    compatible = false;
                    break;
                }
            }
            if (compatible) { selected = method; break; }
        }
        if (selected == null) throw new IllegalStateException("LuckPerms API method is unavailable: " + methodName);
        try {
            return selected.invoke(target, args);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot access LuckPerms API method: " + methodName, failure);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            throw new CompletionException(cause);
        }
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == boolean.class) return Boolean.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }

    private static String validateGroup(String raw) {
        String name = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]{1,32}")) {
            throw new IllegalArgumentException("El grupo debe usar 1-32 caracteres: letras, números, _ o -.");
        }
        return name;
    }

    private static String validatePermission(String raw) {
        String permission = raw == null ? "" : raw.trim();
        if (permission.isEmpty() || permission.length() > 128
                || !permission.matches("[A-Za-z0-9_*.:/-]+")) {
            throw new IllegalArgumentException("Permiso inválido.");
        }
        return permission;
    }
}

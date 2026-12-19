package dev.sourcecore.permissions;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.node.types.PermissionNode;
import org.bukkit.Bukkit;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Optional, non-blocking LuckPerms adapter. No LuckPerms classes are shaded into SourceCore. */
public final class LuckPermsBridge {
    private final LuckPerms api;

    private LuckPermsBridge(LuckPerms api) {
        this.api = api;
    }

    public static Optional<LuckPermsBridge> detect() {
        var plugin = Bukkit.getPluginManager().getPlugin("LuckPerms");
        if (plugin == null || !plugin.isEnabled()) return Optional.empty();
        try {
            return Optional.of(new LuckPermsBridge(LuckPermsProvider.get()));
        } catch (IllegalStateException unavailable) {
            return Optional.empty();
        }
    }

    public boolean available() {
        var plugin = Bukkit.getPluginManager().getPlugin("LuckPerms");
        return plugin != null && plugin.isEnabled();
    }

    public List<String> groups() {
        return api.getGroupManager().getLoadedGroups().stream()
                .map(Group::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public CompletableFuture<String> createGroup(String rawName) {
        String name = validateGroup(rawName);
        return api.getGroupManager().createAndLoadGroup(name).thenCompose(group ->
                api.getGroupManager().saveGroup(group).thenApply(ignored -> group.getName()));
    }

    public CompletableFuture<Void> deleteGroup(String rawName) {
        String name = validateGroup(rawName);
        return api.getGroupManager().loadGroup(name).thenCompose(found -> {
            if (found.isEmpty()) return CompletableFuture.failedFuture(new IllegalArgumentException("Ese grupo no existe."));
            return api.getGroupManager().deleteGroup(found.get());
        });
    }

    public CompletableFuture<List<PermissionEntry>> permissions(String rawGroup) {
        String name = validateGroup(rawGroup);
        return api.getGroupManager().loadGroup(name).thenApply(found -> {
            Group group = found.orElseThrow(() -> new IllegalArgumentException("Ese grupo no existe."));
            return group.getNodes().stream()
                    .filter(PermissionNode.class::isInstance)
                    .map(PermissionNode.class::cast)
                    .map(node -> new PermissionEntry(node.getPermission(), node.getValue()))
                    .sorted((left, right) -> left.permission().compareToIgnoreCase(right.permission()))
                    .toList();
        });
    }

    public CompletableFuture<Void> setPermission(String rawGroup, String rawPermission, boolean value) {
        String groupName = validateGroup(rawGroup);
        String permission = validatePermission(rawPermission);
        return api.getGroupManager().loadGroup(groupName).thenCompose(found -> {
            Group group = found.orElseThrow(() -> new IllegalArgumentException("Ese grupo no existe."));
            Node node = PermissionNode.builder(permission).value(value).build();
            group.data().add(node);
            return api.getGroupManager().saveGroup(group);
        });
    }

    public CompletableFuture<Void> removePermission(String rawGroup, String rawPermission) {
        String groupName = validateGroup(rawGroup);
        String permission = validatePermission(rawPermission);
        return api.getGroupManager().loadGroup(groupName).thenCompose(found -> {
            Group group = found.orElseThrow(() -> new IllegalArgumentException("Ese grupo no existe."));
            group.data().remove(PermissionNode.builder(permission).build());
            group.data().remove(PermissionNode.builder(permission).value(false).build());
            return api.getGroupManager().saveGroup(group);
        });
    }

    public CompletableFuture<Void> setUserGroup(UUID player, String rawGroup, boolean add) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador inválido."));
        String group = validateGroup(rawGroup);
        return api.getGroupManager().loadGroup(group).thenCompose(found -> {
            if (found.isEmpty()) return CompletableFuture.failedFuture(new IllegalArgumentException("Ese grupo no existe."));
            InheritanceNode node = InheritanceNode.builder(group).build();
            return api.getUserManager().modifyUser(player, user -> {
                if (add) user.data().add(node);
                else user.data().remove(node);
            });
        });
    }

    public CompletableFuture<List<String>> userGroups(UUID player) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador inválido."));
        return api.getUserManager().loadUser(player).thenApply(user -> user.getNodes().stream()
                .filter(InheritanceNode.class::isInstance)
                .map(InheritanceNode.class::cast)
                .map(InheritanceNode::getGroupName)
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList());
    }

    public record PermissionEntry(String permission, boolean value) { }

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
                || !permission.matches("[A-Za-z0-9_*.-]+")) {
            throw new IllegalArgumentException("Permiso inválido.");
        }
        return permission;
    }
}

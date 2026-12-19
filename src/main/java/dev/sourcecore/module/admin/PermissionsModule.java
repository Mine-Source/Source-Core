package dev.sourcecore.module.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.permissions.LuckPermsBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** LuckPerms group administration with a searchable GUI and non-blocking provider calls. */
public final class PermissionsModule implements Module {
    private final SourceCorePlugin plugin;
    private volatile LuckPermsBridge bridge;

    public PermissionsModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "permissions"; }

    @Override
    public void enable() {
        bridge = LuckPermsBridge.detect().orElse(null);
        plugin.commands().register(id(), new PermissionsCommand());
        if (bridge == null) plugin.getLogger().info("Permission management is waiting for the optional LuckPerms plugin.");
    }

    @Override
    public void reload() {
        bridge = LuckPermsBridge.detect().orElse(null);
    }

    @Override
    public void disable() {
        bridge = null;
    }

    private LuckPermsBridge requireBridge(CommandSender sender) {
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) {
            sender.sendMessage(Component.text("La gestión de grupos requiere LuckPerms instalado y activo.", NamedTextColor.RED));
            return null;
        }
        return current;
    }

    private void audit(CommandSender actor, String action, String target, String outcome, String details) {
        if (plugin.audit() == null) return;
        UUID actorId = actor instanceof Player player ? player.getUniqueId() : null;
        plugin.audit().record(actorId, actor.getName(), "permissions." + action, target, outcome, details);
    }

    private void openGroups(Player player) {
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) {
            player.sendMessage(Component.text("Instala LuckPerms para administrar grupos y permisos.", NamedTextColor.RED));
            return;
        }
        List<String> groups;
        try {
            groups = current.groups();
        } catch (RuntimeException failure) {
            player.sendMessage(Component.text("No se pudieron cargar los grupos de LuckPerms.", NamedTextColor.RED));
            return;
        }
        new GroupMenu(player, groups).open();
    }

    private void openGroup(Player player, String group, List<String> groups) {
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) return;
        try {
            current.permissions(group).whenComplete((permissions, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    player.sendMessage(Component.text("No se pudieron cargar los permisos del grupo: " + safeFailure(failure),
                            NamedTextColor.RED));
                    return;
                }
                new GroupDetailMenu(player, group, groups, permissions).open();
            }));
        } catch (RuntimeException failure) {
            player.sendMessage(Component.text("No se pudieron cargar los permisos del grupo: " + safeFailure(failure),
                    NamedTextColor.RED));
        }
    }

    private void createFromGui(Player player, String raw) {
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) return;
        try {
            current.createGroup(raw).whenComplete((name, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    audit(player, "group.create", raw, "FAILURE", safeFailure(failure));
                    player.sendMessage(Component.text("No se pudo crear el grupo: " + safeFailure(failure), NamedTextColor.RED));
                } else {
                    audit(player, "group.create", name, "SUCCESS", "created via GUI");
                    player.sendMessage(Component.text("Grupo creado: " + name, NamedTextColor.GREEN));
                    openGroups(player);
                }
            }));
        } catch (RuntimeException invalid) {
            player.sendMessage(Component.text("Nombre de grupo inválido: " + safeFailure(invalid), NamedTextColor.RED));
        }
    }

    private void changeUserGroupFromGui(Player viewer, String group, boolean add, String rawPlayer,
                                         List<String> groups) {
        if (!viewer.isOnline()) return;
        Player target = Bukkit.getPlayerExact(rawPlayer == null ? "" : rawPlayer.trim());
        if (target == null) {
            viewer.sendMessage(Component.text("El jugador debe estar conectado para asignarle un grupo desde la GUI.", NamedTextColor.RED));
            return;
        }
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) return;
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        try {
            current.setUserGroup(targetId, group, add).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (failure != null) {
                    audit(viewer, add ? "user-group.add" : "user-group.remove", targetId.toString(), "FAILURE",
                            "group=" + group + "; " + safeFailure(failure));
                    viewer.sendMessage(Component.text("No se pudo actualizar el grupo: " + safeFailure(failure), NamedTextColor.RED));
                } else {
                    audit(viewer, add ? "user-group.add" : "user-group.remove", targetId.toString(), "SUCCESS",
                            "group=" + group + "; target=" + targetName);
                    viewer.sendMessage(Component.text((add ? "Grupo asignado a " : "Grupo retirado de ")
                            + targetName + ".", NamedTextColor.GREEN));
                    openGroup(viewer, group, groups);
                }
            }));
        } catch (RuntimeException failure) {
            viewer.sendMessage(Component.text("No se pudo actualizar el grupo: " + safeFailure(failure), NamedTextColor.RED));
        }
    }

    private void addPermissionFromGui(Player player, String group, List<String> groups, String permission) {
        LuckPermsBridge current = bridge;
        if (current == null || !current.available()) return;
        try {
            current.setPermission(group, permission, true).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    audit(player, "permission.grant", group, "FAILURE", permission + "; " + safeFailure(failure));
                    player.sendMessage(Component.text("No se pudo añadir el permiso: " + safeFailure(failure), NamedTextColor.RED));
                } else {
                    audit(player, "permission.grant", group, "SUCCESS", permission);
                    openGroup(player, group, groups);
                }
            }));
        } catch (RuntimeException invalid) {
            player.sendMessage(Component.text("Nodo de permiso inválido: " + safeFailure(invalid), NamedTextColor.RED));
        }
    }

    private static String safeFailure(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private final class GroupMenu extends PagedMenu<String> {
        private final List<String> groups;

        private GroupMenu(Player viewer, List<String> groups) {
            super(plugin, viewer);
            this.groups = List.copyOf(groups);
        }

        @Override protected Component title() {
            return plugin.messenger().component(viewer, "gui.permissions.groups-title");
        }

        @Override protected List<String> entries() { return groups; }
        @Override protected ItemStack icon(String group) {
            return ItemBuilder.of(Material.NAME_TAG)
                    .name(Component.text(group, NamedTextColor.GREEN))
                    .lore(List.of(plugin.messenger().component(viewer, "gui.permissions.group-help")))
                    .build();
        }

        @Override protected String searchText(String group) { return group; }
        @Override protected boolean searchable() { return true; }

        @Override protected void onSelect(String group, MenuItem.MenuClick click) {
            openGroup(viewer, group, groups);
        }

        @Override protected void extraButtons() {
            set(46, ItemBuilder.of(Material.ANVIL).name(plugin.messenger().component(viewer, "gui.permissions.create-group"))
                    .lore(List.of(plugin.messenger().component(viewer, "gui.permissions.create-group-lore"))).build(), click ->
                    plugin.menus().input().prompt(viewer, "gui.permissions.group-name",
                            input -> createFromGui(viewer, input), this::open));
        }

        @Override protected Supplier<Menu> parent() { return () -> null; }
    }

    private final class GroupDetailMenu extends PagedMenu<LuckPermsBridge.PermissionEntry> {
        private final String group;
        private final List<String> groups;
        private final List<LuckPermsBridge.PermissionEntry> entries;

        private GroupDetailMenu(Player viewer, String group, List<String> groups,
                                List<LuckPermsBridge.PermissionEntry> entries) {
            super(plugin, viewer);
            this.group = group;
            this.groups = List.copyOf(groups);
            this.entries = List.copyOf(entries);
        }

        @Override protected Component title() {
            return plugin.messenger().component(viewer, "gui.permissions.group-title",
                    dev.sourcecore.lang.Messenger.p("group", group));
        }

        @Override protected List<LuckPermsBridge.PermissionEntry> entries() { return entries; }
        @Override protected boolean searchable() { return true; }
        @Override protected String searchText(LuckPermsBridge.PermissionEntry entry) { return entry.permission(); }

        @Override protected ItemStack icon(LuckPermsBridge.PermissionEntry entry) {
            return ItemBuilder.of(entry.value() ? Material.LIME_DYE : Material.RED_DYE)
                    .name(Component.text(entry.permission(), entry.value() ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .lore(List.of(plugin.messenger().component(viewer, entry.value()
                                    ? "gui.permissions.allowed" : "gui.permissions.denied"),
                            plugin.messenger().component(viewer, "gui.permissions.remove-node"),
                            plugin.messenger().component(viewer, "gui.permissions.toggle-node")))
                    .build();
        }

        @Override protected void onSelect(LuckPermsBridge.PermissionEntry entry, MenuItem.MenuClick click) {
            LuckPermsBridge current = bridge;
            if (current == null || !current.available()) return;
            try {
                var action = click.isRight()
                        ? current.setPermission(group, entry.permission(), !entry.value())
                        : current.removePermission(group, entry.permission());
                action.whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) {
                        audit(viewer, click.isRight() ? "permission.toggle" : "permission.remove",
                                group, "FAILURE", entry.permission() + "; " + safeFailure(failure));
                        viewer.sendMessage(Component.text("No se pudo actualizar el nodo: " + safeFailure(failure), NamedTextColor.RED));
                    } else {
                        audit(viewer, click.isRight() ? "permission.toggle" : "permission.remove",
                                group, "SUCCESS", entry.permission());
                        openGroup(viewer, group, groups);
                    }
                }));
            } catch (RuntimeException invalid) {
                viewer.sendMessage(Component.text("El nodo no se puede modificar: " + safeFailure(invalid), NamedTextColor.RED));
            }
        }

        @Override protected void extraButtons() {
            set(46, ItemBuilder.of(Material.WRITABLE_BOOK).name(plugin.messenger().component(viewer, "gui.permissions.add-permission"))
                    .lore(List.of(plugin.messenger().component(viewer, "gui.permissions.add-permission-lore"))).build(), click ->
                    plugin.menus().input().prompt(viewer, "gui.permissions.permission-node",
                            input -> addPermissionFromGui(viewer, group, groups, input), () -> openGroup(viewer, group, groups)));
            set(51, ItemBuilder.of(Material.PLAYER_HEAD)
                    .name(plugin.messenger().component(viewer, "gui.permissions.assign-player"))
                    .lore(List.of(plugin.messenger().component(viewer, "gui.permissions.assign-player-lore"))).build(), click ->
                    plugin.menus().input().prompt(viewer, "gui.permissions.player-name",
                            input -> changeUserGroupFromGui(viewer, group, true, input, groups),
                            () -> openGroup(viewer, group, groups)));
            set(52, ItemBuilder.of(Material.BARRIER)
                    .name(plugin.messenger().component(viewer, "gui.permissions.remove-player"))
                    .lore(List.of(plugin.messenger().component(viewer, "gui.permissions.remove-player-lore"))).build(), click ->
                    plugin.menus().input().prompt(viewer, "gui.permissions.player-name",
                            input -> changeUserGroupFromGui(viewer, group, false, input, groups),
                            () -> openGroup(viewer, group, groups)));
        }

        @Override protected Supplier<Menu> parent() { return () -> new GroupMenu(viewer, groups); }
    }

    private final class PermissionsCommand extends SimpleCommand {
        private PermissionsCommand() { super(plugin, "permissions", "sourcecore.admin.permissions"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            LuckPermsBridge current = requireBridge(sender);
            if (current == null) return;
            if (args.length == 0 || args[0].equalsIgnoreCase("gui")) {
                if (sender instanceof Player player) openGroups(player);
                else sender.sendMessage(Component.text("Uso: /permissions groups|create|delete|grant|deny|remove|user"));
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "groups" -> sender.sendMessage(Component.text("Grupos: " + String.join(", ", current.groups()), NamedTextColor.YELLOW));
                case "create" -> {
                    if (args.length != 2) { usage(sender); return; }
                    current.createGroup(args[1]).whenComplete((name, failure) -> plugin.runSync(() -> {
                        audit(sender, "group.create", failure == null ? name : args[1],
                                failure == null ? "SUCCESS" : "FAILURE",
                                failure == null ? "created via command" : safeFailure(failure));
                        sender.sendMessage(failure == null ? Component.text("Grupo creado: " + name, NamedTextColor.GREEN)
                                : Component.text("No se pudo crear: " + safeFailure(failure), NamedTextColor.RED));
                    }));
                }
                case "delete" -> {
                    if (args.length != 2) { usage(sender); return; }
                    current.deleteGroup(args[1]).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        audit(sender, "group.delete", args[1], failure == null ? "SUCCESS" : "FAILURE",
                                failure == null ? "deleted via command" : safeFailure(failure));
                        sender.sendMessage(failure == null ? Component.text("Grupo eliminado.", NamedTextColor.GREEN)
                                : Component.text("No se pudo eliminar: " + safeFailure(failure), NamedTextColor.RED));
                    }));
                }
                case "grant", "deny", "remove" -> {
                    if (args.length != 3) { usage(sender); return; }
                    java.util.concurrent.CompletableFuture<Void> operation = args[0].equalsIgnoreCase("remove")
                            ? current.removePermission(args[1], args[2])
                            : current.setPermission(args[1], args[2], args[0].equalsIgnoreCase("grant"));
                    operation.whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        audit(sender, args[0].toLowerCase(Locale.ROOT), args[1],
                                failure == null ? "SUCCESS" : "FAILURE",
                                args[2] + (failure == null ? "" : "; " + safeFailure(failure)));
                        sender.sendMessage(failure == null ? Component.text("Permiso actualizado.", NamedTextColor.GREEN)
                                : Component.text("No se pudo actualizar: " + safeFailure(failure), NamedTextColor.RED));
                    }));
                }
                case "user" -> {
                    if (args.length != 3 && args.length != 4) { usage(sender); return; }
                    Player target = findOnline(sender, args[1]);
                    if (target == null) return;
                    UUID targetId = target.getUniqueId();
                    if (args.length == 3 && args[2].equalsIgnoreCase("list")) {
                        current.userGroups(targetId).whenComplete((groups, failure) -> plugin.runSync(() -> {
                            if (failure != null) sender.sendMessage(Component.text("No se pudieron consultar los grupos.", NamedTextColor.RED));
                            else sender.sendMessage(Component.text("Grupos de " + target.getName() + ": "
                                    + (groups.isEmpty() ? "ninguno" : String.join(", ", groups)), NamedTextColor.YELLOW));
                        }));
                        return;
                    }
                    if (args.length != 4) { usage(sender); return; }
                    if (!args[3].equalsIgnoreCase("add") && !args[3].equalsIgnoreCase("remove")) {
                        usage(sender); return;
                    }
                    boolean add = args[3].equalsIgnoreCase("add");
                    current.setUserGroup(targetId, args[2], add).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        audit(sender, add ? "user-group.add" : "user-group.remove", targetId.toString(),
                                failure == null ? "SUCCESS" : "FAILURE",
                                "group=" + args[2] + "; target=" + target.getName()
                                        + (failure == null ? "" : "; " + safeFailure(failure)));
                        sender.sendMessage(failure == null ? Component.text("Grupo actualizado para " + target.getName() + ".", NamedTextColor.GREEN)
                                : Component.text("No se pudo actualizar el grupo: " + safeFailure(failure), NamedTextColor.RED));
                    }));
                }
                default -> usage(sender);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("gui", "groups", "create", "delete", "grant", "deny", "remove", "user"));
            if (args.length == 2 && Set.of("delete", "grant", "deny", "remove").contains(args[0].toLowerCase(Locale.ROOT)))
                return filter(args[1], currentGroups());
            if (args.length == 2 && args[0].equalsIgnoreCase("user")) return onlineNames(sender, args[1]);
            if (args.length == 3 && args[0].equalsIgnoreCase("user")) {
                java.util.ArrayList<String> options = new java.util.ArrayList<>(currentGroups());
                options.add("list");
                return filter(args[2], options);
            }
            if (args.length == 4 && args[0].equalsIgnoreCase("user"))
                return filter(args[3], List.of("add", "remove"));
            return List.of();
        }

        private List<String> currentGroups() {
            LuckPermsBridge current = bridge;
            return current == null || !current.available() ? List.of() : current.groups();
        }
    }
}

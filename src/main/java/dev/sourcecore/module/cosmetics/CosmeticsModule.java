package dev.sourcecore.module.cosmetics;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.cosmetics.CosmeticService;
import dev.sourcecore.cosmetics.CosmeticsMenu;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Unified cosmetics module; purchases use the shared economy and all ownership lives in SourceCore SQLite. */
public final class CosmeticsModule implements Module {
    private final SourceCorePlugin plugin;
    private CosmeticService service;

    public CosmeticsModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "cosmetics"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new CosmeticService(plugin);
        service.start();
        plugin.services().register(CosmeticService.class, service, id());
        plugin.commands().register(id(), new CosmeticsCommand());
    }

    @Override
    public void reload() {
        if (service != null) service.reload();
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        plugin.services().unregisterOwner(id());
        if (service != null) service.stop();
        service = null;
    }

    private final class CosmeticsCommand extends SimpleCommand {
        private CosmeticsCommand() {
            super(plugin, "cosmetics", "sourcecore.cosmetics.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 0 && Set.of("reload", "grant", "revoke", "status").contains(args[0].toLowerCase(Locale.ROOT))) {
                if (!sender.hasPermission("sourcecore.cosmetics.admin")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                switch (args[0].toLowerCase(Locale.ROOT)) {
                    case "reload" -> {
                        if (args.length != 1) { plugin.messenger().send(sender, "cosmetics.admin-usage"); return; }
                        service.reload();
                        plugin.messenger().ok(sender, "cosmetics.reloaded");
                    }
                    case "grant", "revoke" -> administer(sender, args, args[0].equalsIgnoreCase("grant"));
                    case "status" -> inspectPurchase(sender, args);
                    default -> { }
                }
                return;
            }
            if (!(sender instanceof Player player)) {
                plugin.messenger().error(sender, "errors.player-only");
                return;
            }
            if (args.length > 0) {
                plugin.messenger().send(player, "cosmetics.usage");
                return;
            }
            new CosmeticsMenu(plugin, service, player).open();
        }

        private void inspectPurchase(CommandSender sender, String[] args) {
            if (args.length != 4) {
                plugin.messenger().send(sender, "cosmetics.admin-usage");
                return;
            }
            CosmeticService.Type type;
            try { type = CosmeticService.Type.valueOf(args[2].toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException invalid) {
                plugin.messenger().error(sender, "cosmetics.item-not-found");
                return;
            }
            String targetName = args[1];
            UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
            Player online = Bukkit.getPlayerExact(targetName);
            CompletableFuture<UUID> lookup;
            if (online != null) lookup = CompletableFuture.completedFuture(online.getUniqueId());
            else {
                try { lookup = CompletableFuture.completedFuture(UUID.fromString(targetName)); }
                catch (IllegalArgumentException invalidUuid) {
                    lookup = plugin.players().repository().findByName(targetName)
                            .thenApply(found -> found.map(data -> data.uuid()).orElse(null));
                }
            }
            lookup.thenCompose(owner -> owner == null ? CompletableFuture.completedFuture(java.util.Optional.<CosmeticService.PurchaseStatus>empty())
                    : service.purchaseStatus(owner, type, args[3]))
                    .whenComplete((status, failure) -> plugin.runSync(() -> {
                        if (failure != null) {
                            plugin.messenger().error(sender, "errors.database");
                        } else if (status == null || status.isEmpty()) {
                            plugin.messenger().send(sender, "cosmetics.admin-no-change");
                        } else {
                            CosmeticService.PurchaseStatus value = status.get();
                            plugin.messenger().send(sender, "cosmetics.admin-status",
                                    dev.sourcecore.lang.Messenger.p("player", targetName),
                                    dev.sourcecore.lang.Messenger.p("item", args[3]),
                                    dev.sourcecore.lang.Messenger.p("state", value.state()),
                                    dev.sourcecore.lang.Messenger.p("amount", value.amount().toPlainString()),
                                    dev.sourcecore.lang.Messenger.p("currency", value.currency()),
                                    dev.sourcecore.lang.Messenger.p("operation", value.purchaseId()),
                                    dev.sourcecore.lang.Messenger.p("error", value.lastError() == null ? "-" : value.lastError()));
                            if (plugin.audit() != null) plugin.audit().record(actor, sender.getName(),
                                    "cosmetics.purchase-status", targetName, "SUCCESS",
                                    type.name().toLowerCase(Locale.ROOT) + ":" + args[3] + ":" + value.state());
                        }
                    }));
        }

        private void administer(CommandSender sender, String[] args, boolean grant) {
            if (args.length != 4) {
                plugin.messenger().send(sender, "cosmetics.admin-usage");
                return;
            }
            CosmeticService.Type type;
            try { type = CosmeticService.Type.valueOf(args[2].toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException invalid) {
                plugin.messenger().error(sender, "cosmetics.item-not-found");
                return;
            }
            CosmeticService.Item item = service.item(type, args[3]);
            if (item == null) {
                plugin.messenger().error(sender, "cosmetics.item-not-found");
                return;
            }
            String targetName = args[1];
            CompletableFuture<UUID> lookup;
            Player online = Bukkit.getPlayerExact(targetName);
            if (online != null) lookup = CompletableFuture.completedFuture(online.getUniqueId());
            else {
                try { lookup = CompletableFuture.completedFuture(UUID.fromString(targetName)); }
                catch (IllegalArgumentException invalidUuid) {
                    lookup = plugin.players().repository().findByName(targetName)
                            .thenApply(found -> found.map(data -> data.uuid()).orElse(null));
                }
            }
            UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            lookup.thenCompose(owner -> {
                if (owner == null) return CompletableFuture.completedFuture(false);
                return grant ? service.grant(owner, item) : service.revoke(owner, item);
            }).whenComplete((changed, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().error(sender, "errors.database");
                } else if (changed == null || !changed) {
                    plugin.messenger().send(sender, "cosmetics.admin-no-change");
                } else {
                    plugin.messenger().ok(sender, grant ? "cosmetics.admin-granted" : "cosmetics.admin-revoked",
                            dev.sourcecore.lang.Messenger.p("player", targetName),
                            dev.sourcecore.lang.Messenger.p("item", item.display()));
                    if (plugin.audit() != null) plugin.audit().record(actor, actorName,
                            grant ? "cosmetics.grant" : "cosmetics.revoke", targetName, "SUCCESS",
                            type.name().toLowerCase(Locale.ROOT) + ":" + item.id());
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1 && sender.hasPermission("sourcecore.cosmetics.admin")) {
                return filter(args[0], List.of("reload", "grant", "revoke", "status"));
            }
            if (args.length == 3 && sender.hasPermission("sourcecore.cosmetics.admin")
                    && (args[0].equalsIgnoreCase("grant") || args[0].equalsIgnoreCase("revoke") || args[0].equalsIgnoreCase("status"))) {
                return filter(args[2], java.util.Arrays.stream(CosmeticService.Type.values()).map(type -> type.name().toLowerCase(Locale.ROOT)).toList());
            }
            if (args.length == 4 && sender.hasPermission("sourcecore.cosmetics.admin")
                    && (args[0].equalsIgnoreCase("grant") || args[0].equalsIgnoreCase("revoke")
                    || args[0].equalsIgnoreCase("status"))) {
                try {
                    CosmeticService.Type type = CosmeticService.Type.valueOf(args[2].toUpperCase(Locale.ROOT));
                    return filter(args[3], service.items(type).stream().map(CosmeticService.Item::id).toList());
                } catch (IllegalArgumentException ignored) { return List.of(); }
            }
            return List.of();
        }
    }
}

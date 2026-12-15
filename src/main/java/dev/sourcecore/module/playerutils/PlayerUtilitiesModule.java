package dev.sourcecore.module.playerutils;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.view.builder.LocationInventoryViewBuilder;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffectType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Estaciones virtuales y utilidades básicas de jugador (heal, feed, fly, speed, god, ext, repair, more, hat). */
public final class PlayerUtilitiesModule extends AbstractModule implements Listener {

    private static final List<PotionEffectType> NEGATIVE_EFFECTS = List.of(
            PotionEffectType.SLOWNESS, PotionEffectType.MINING_FATIGUE, PotionEffectType.NAUSEA,
            PotionEffectType.BLINDNESS, PotionEffectType.HUNGER, PotionEffectType.WEAKNESS,
            PotionEffectType.POISON, PotionEffectType.WITHER, PotionEffectType.LEVITATION,
            PotionEffectType.DARKNESS, PotionEffectType.UNLUCK);

    private record FlightState(GameMode gameMode, boolean allowFlight, boolean flying) {
    }

    private record SpeedState(float walkSpeed, float flySpeed, boolean walkChanged, boolean flyChanged) {
    }

    private final Set<UUID> god = new HashSet<>();
    private final Set<UUID> fly = new HashSet<>();
    private final Set<UUID> speedChanged = new HashSet<>();
    private final Map<UUID, FlightState> originalFlight = new HashMap<>();
    private final Map<UUID, SpeedState> originalSpeeds = new HashMap<>();
    private final Map<UUID, Long> noFallUntilNanos = new HashMap<>();

    public PlayerUtilitiesModule(SourceCorePlugin plugin) {
        super(plugin, "player-utilities");
    }

    @Override
    protected void start() {
        listen(this);
        commands(
                station("craft", "sourcecore.craft", p -> openVirtualStation(p, MenuType.CRAFTING)),
                station("anvil", "sourcecore.anvil", p -> openVirtualStation(p, MenuType.ANVIL)),
                station("grindstone", "sourcecore.grindstone", p -> openVirtualStation(p, MenuType.GRINDSTONE)),
                station("loom", "sourcecore.loom", p -> openVirtualStation(p, MenuType.LOOM)),
                station("stonecutter", "sourcecore.stonecutter", p -> openVirtualStation(p, MenuType.STONECUTTER)),
                station("cartography", "sourcecore.cartography", p -> openVirtualStation(p, MenuType.CARTOGRAPHY_TABLE)),
                station("smithing", "sourcecore.smithing", p -> openVirtualStation(p, MenuType.SMITHING)),
                station("enchanting", "sourcecore.enchanting", p -> openVirtualStation(p, MenuType.ENCHANTMENT)),
                new EnderChestCommand(), new DisposeCommand(), new HatCommand(),
                new HealCommand(), new FeedCommand(), new FlyCommand(), new SpeedCommand(),
                new GodCommand(), new ExtCommand(), new RepairCommand(), new MoreCommand());
    }

    @Override
    protected void stop() {
        // Desactivar/recargar el módulo no equivale a que el jugador confirme el descarte.
        // Devuelve todo el contenido antes de cerrar para que InventoryCloseEvent no lo destruya.
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof DisposeHolder) {
                Inventory inventory = player.getOpenInventory().getTopInventory();
                ItemStack[] contents = inventory.getContents();
                inventory.clear();
                for (ItemStack stack : contents) {
                    if (stack != null && !stack.getType().isAir()) {
                        give(player, stack);
                    }
                }
                player.closeInventory();
            }
        }
        for (UUID id : new HashSet<>(fly)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                restoreFlight(player);
            }
        }
        for (UUID id : new HashSet<>(speedChanged)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                resetSpeeds(player);
            }
        }
        god.clear();
        fly.clear();
        speedChanged.clear();
        originalFlight.clear();
        originalSpeeds.clear();
        noFallUntilNanos.clear();
    }

    public boolean isGod(UUID id) {
        return god.contains(id);
    }

    // ---- Listeners ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            if (god.contains(player.getUniqueId())) {
                event.setCancelled(true);
                player.setFireTicks(0);
                return;
            }
            if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
                Long until = noFallUntilNanos.get(player.getUniqueId());
                if (until != null) {
                    if (System.nanoTime() - until <= 0L) {
                        event.setCancelled(true);
                    } else {
                        noFallUntilNanos.remove(player.getUniqueId());
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && god.contains(player.getUniqueId())
                && event.getFoodLevel() < player.getFoodLevel()) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onGameMode(PlayerGameModeChangeEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (fly.contains(id)) {
            later(() -> {
                Player player = Bukkit.getPlayer(id);
                if (player != null && fly.contains(id)) {
                    player.setAllowFlight(true);
                }
            }, 1L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        god.remove(id);
        noFallUntilNanos.remove(id);
        // Restaura el estado que tenía antes de que SourceCore lo modificara.
        if (fly.remove(id)) {
            restoreFlight(player);
        }
        if (speedChanged.remove(id)) {
            resetSpeeds(player);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        Inventory inventory = event.getInventory();
        if (inventory.getHolder() instanceof DisposeHolder) {
            int destroyed = 0;
            for (ItemStack stack : inventory.getContents()) {
                if (stack != null && !stack.getType().isAir()) {
                    destroyed += stack.getAmount();
                }
            }
            inventory.clear();
            if (destroyed > 0 && event.getPlayer() instanceof Player player) {
                plugin.messenger().send(player, "player.dispose.destroyed", Messenger.p("amount", destroyed));
            }
        }
    }

    // ---- Estaciones ----

    private <V extends InventoryView> InventoryView openVirtualStation(
            Player player, MenuType.Typed<V, LocationInventoryViewBuilder<V>> type) {
        V view = type.builder()
                // Sin location: es una estación virtual portátil, no está vinculada a un bloque del mundo.
                .checkReachable(false)
                .build(player);
        player.openInventory(view.getTopInventory());
        return view;
    }

    private SimpleCommand station(String name, String permission, Function<Player, InventoryView> opener) {
        return new SimpleCommand(plugin, name, permission) {
            @Override
            protected void run(CommandSender sender, String label, String[] args) {
                Player player = requirePlayer(sender);
                if (player == null) {
                    return;
                }
                if (opener.apply(player) == null) {
                    plugin.messenger().error(player, "player.station-failed");
                }
            }
        };
    }

    private final class EnderChestCommand extends SimpleCommand {
        EnderChestCommand() {
            super(PlayerUtilitiesModule.this.plugin, "enderchest", "sourcecore.enderchest", "ec", "echest");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            Player target = player;
            if (args.length >= 1) {
                if (!sender.hasPermission("sourcecore.enderchest.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                target = findOnline(sender, args[0]);
                if (target == null) {
                    return;
                }
            }
            player.openInventory(target.getEnderChest());
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 && sender.hasPermission("sourcecore.enderchest.others") ? onlineNames(sender, args[0]) : List.of();
        }
    }

    private final class DisposeCommand extends SimpleCommand {
        DisposeCommand() {
            super(PlayerUtilitiesModule.this.plugin, "dispose", "sourcecore.dispose", "trash", "basura");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            DisposeHolder holder = new DisposeHolder();
            Component title = plugin.messenger().component(player, "gui.dispose.title");
            Inventory inventory = Bukkit.createInventory(holder, 54, dev.sourcecore.util.Platform.legacy(title));
            holder.inventory = inventory;
            player.openInventory(inventory);
        }
    }

    private final class HatCommand extends SimpleCommand {
        HatCommand() {
            super(PlayerUtilitiesModule.this.plugin, "hat", "sourcecore.hat");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            PlayerInventory inv = player.getInventory();
            ItemStack hand = inv.getItemInMainHand();
            if (hand.getType().isAir()) {
                plugin.messenger().error(player, "errors.no-item");
                return;
            }
            ItemStack old = inv.getHelmet();
            if (old != null && !old.getType().isAir() && old.containsEnchantment(Enchantment.BINDING_CURSE)
                    && player.getGameMode() != GameMode.CREATIVE) {
                plugin.messenger().error(player, "player.hat.binding");
                return;
            }
            ItemStack hat = hand.clone();
            hat.setAmount(1);
            if (hand.getAmount() > 1) {
                hand.setAmount(hand.getAmount() - 1);
                inv.setItemInMainHand(hand);
                inv.setHelmet(hat);
                if (old != null && !old.getType().isAir()) {
                    give(player, old);
                }
            } else {
                inv.setHelmet(hat);
                inv.setItemInMainHand(old == null || old.getType().isAir() ? null : old);
            }
            plugin.messenger().ok(player, "player.hat.done");
        }
    }

    /** Entrega un objeto al jugador; si el mundo bloquea el drop, intenta guardarlo en su ender chest. */
    private void give(Player player, ItemStack stack) {
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(stack);
        boolean storedInEnderChest = false;
        long unrecoveredAmount = 0L;
        String unrecoveredType = null;
        for (ItemStack left : leftovers.values()) {
            boolean dropped = false;
            try {
                var entity = player.getWorld().dropItem(player.getLocation(), left);
                dropped = entity != null && entity.isValid();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "No se pudo soltar el sobrante de " + left.getType() + " para " + player.getName(), ex);
            }
            if (dropped) {
                continue;
            }
            try {
                Map<Integer, ItemStack> enderLeftovers = player.getEnderChest().addItem(left);
                if (enderLeftovers.isEmpty()) {
                    storedInEnderChest = true;
                } else {
                    for (ItemStack remaining : enderLeftovers.values()) {
                        unrecoveredAmount += remaining.getAmount();
                        if (unrecoveredType == null) unrecoveredType = remaining.getType().name();
                    }
                }
            } catch (RuntimeException ex) {
                unrecoveredAmount += left.getAmount();
                if (unrecoveredType == null) unrecoveredType = left.getType().name();
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "Fallo al devolver objetos a " + player.getName(), ex);
            }
        }
        if (storedInEnderChest) {
            plugin.messenger().send(player, "player.items.returned-to-enderchest");
        }
        if (unrecoveredAmount > 0L) {
            plugin.getLogger().severe("No se pudieron recuperar " + unrecoveredAmount + " objetos (" + unrecoveredType
                    + ") de " + player.getName() + ": inventario y ender chest llenos o spawn cancelado.");
            plugin.messenger().error(player, "errors.internal");
        }
    }

    // ---- Comandos con objetivo ----

    /** Evita que utilidades administrativas alteren el snapshot autoritativo de una partida SourceGames. */
    private boolean blockedByActiveGame(CommandSender sender, Player target) {
        if (target.hasMetadata("sourcegames:active-session")) {
            plugin.messenger().error(sender, "errors.player-in-game");
            return true;
        }
        return false;
    }

    private abstract class TargetCommand extends SimpleCommand {
        private final String base;

        TargetCommand(String name, String permission, String... aliases) {
            super(PlayerUtilitiesModule.this.plugin, name, permission, aliases);
            this.base = permission;
        }

        /** Jugador objetivo en args[index] o el propio remitente. null si hubo un error ya notificado. */
        protected Player target(CommandSender sender, String[] args, int index) {
            Player target;
            if (args.length > index) {
                if (!sender.hasPermission(base + ".others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return null;
                }
                target = findOnline(sender, args[index]);
            } else {
                target = requirePlayer(sender);
            }
            return target != null && blockedByActiveGame(sender, target) ? null : target;
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 && sender.hasPermission(base + ".others") ? onlineNames(sender, args[0]) : List.of();
        }

        protected void feedback(CommandSender sender, Player target, String doneKey, String otherKey) {
            plugin.messenger().ok(target, doneKey);
            if (!sender.equals(target)) {
                plugin.messenger().ok(sender, otherKey, Messenger.p("player", target.getName()));
            }
        }
    }

    private final class HealCommand extends TargetCommand {
        HealCommand() {
            super("heal", "sourcecore.heal");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target = target(sender, args, 0);
            if (target == null) {
                return;
            }
            AttributeInstance max = target.getAttribute(Attribute.MAX_HEALTH);
            target.setHealth(max == null ? 20.0 : max.getValue());
            if (cfgBool("player-utilities.heal.restore-food", true)) {
                target.setFoodLevel(20);
                target.setSaturation(10f);
            }
            if (cfgBool("player-utilities.heal.extinguish", true)) {
                target.setFireTicks(0);
            }
            if (cfgBool("player-utilities.heal.clear-negative-effects", true)) {
                for (PotionEffectType type : NEGATIVE_EFFECTS) {
                    target.removePotionEffect(type);
                }
            }
            feedback(sender, target, "player.heal.done", "player.heal.other");
        }
    }

    private final class FeedCommand extends TargetCommand {
        FeedCommand() {
            super("feed", "sourcecore.feed");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target = target(sender, args, 0);
            if (target == null) {
                return;
            }
            target.setFoodLevel(20);
            target.setSaturation(Math.max(0, Math.min(20, cfgInt("player-utilities.feed.saturation", 5))));
            target.setExhaustion(0f);
            feedback(sender, target, "player.feed.done", "player.feed.other");
        }
    }

    private final class ExtCommand extends TargetCommand {
        ExtCommand() {
            super("ext", "sourcecore.ext", "extinguish");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target = target(sender, args, 0);
            if (target == null) {
                return;
            }
            target.setFireTicks(0);
            feedback(sender, target, "player.ext.done", "player.ext.other");
        }
    }

    private final class GodCommand extends TargetCommand {
        GodCommand() {
            super("god", "sourcecore.god");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target = target(sender, args, 0);
            if (target == null) {
                return;
            }
            boolean enable = god.add(target.getUniqueId());
            if (!enable) {
                god.remove(target.getUniqueId());
            }
            feedback(sender, target, enable ? "player.god.on" : "player.god.off",
                    enable ? "player.god.other-on" : "player.god.other-off");
        }
    }

    private final class FlyCommand extends TargetCommand {
        FlyCommand() {
            super("fly", "sourcecore.fly");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target = target(sender, args, 0);
            if (target == null) {
                return;
            }
            UUID id = target.getUniqueId();
            boolean enable = !fly.contains(id);
            if (enable) {
                originalFlight.putIfAbsent(id, new FlightState(target.getGameMode(), target.getAllowFlight(), target.isFlying()));
                fly.add(id);
                target.setAllowFlight(true);
                // isOnGround() depende del cliente y no es fiable; usa caída/velocidad del servidor.
                if (target.getFallDistance() > 0.0f || target.getVelocity().getY() < -0.01) {
                    target.setFlying(true);
                }
            } else {
                fly.remove(id);
                restoreFlight(target);
            }
            feedback(sender, target, enable ? "player.fly.on" : "player.fly.off",
                    enable ? "player.fly.other-on" : "player.fly.other-off");
        }
    }

    private void resetSpeeds(Player player) {
        SpeedState original = originalSpeeds.remove(player.getUniqueId());
        if (original == null) {
            return;
        }
        if (original.walkChanged()) {
            player.setWalkSpeed(original.walkSpeed());
        }
        if (original.flyChanged()) {
            player.setFlySpeed(original.flySpeed());
        }
    }

    private void restoreFlight(Player player) {
        FlightState original = originalFlight.remove(player.getUniqueId());
        if (original == null) {
            return;
        }
        GameMode mode = player.getGameMode();
        // El modo de juego actual es la autoridad sobre el vuelo creativo/espectador.
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
            return;
        }
        boolean originallyCreative = original.gameMode() == GameMode.CREATIVE
                || original.gameMode() == GameMode.SPECTATOR;
        if (player.isFlying() && (!original.flying() || originallyCreative)) {
            noFallUntilNanos.put(player.getUniqueId(), System.nanoTime() + 15_000_000_000L);
            player.setFlying(false);
        }
        // No trasladar el permiso de vuelo creativo/espectador a supervivencia o aventura.
        // Si se activó en supervivencia, sí se conserva el estado previo de otro proveedor de vuelo.
        player.setAllowFlight(originallyCreative ? false : original.allowFlight());
    }

    private final class SpeedCommand extends SimpleCommand {
        SpeedCommand() {
            super(PlayerUtilitiesModule.this.plugin, "speed", "sourcecore.speed");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            int max = Math.max(1, Math.min(10, cfgInt("player-utilities.speed-max", 5)));
            int index = 1;
            Boolean flyMode = null;
            if (args.length > index && (args[index].equalsIgnoreCase("fly") || args[index].equalsIgnoreCase("walk"))) {
                flyMode = args[index].equalsIgnoreCase("fly");
                index++;
            }
            Player target;
            if (args.length > index) {
                if (!sender.hasPermission("sourcecore.speed.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                target = findOnline(sender, args[index]);
            } else {
                target = requirePlayer(sender);
            }
            if (target == null || blockedByActiveGame(sender, target)) {
                return;
            }
            boolean fly = flyMode != null ? flyMode : target.isFlying();
            String mode = plugin.messenger().plain(sender, fly ? "player.speed.mode-fly" : "player.speed.mode-walk");
            if (args[0].equalsIgnoreCase("reset")) {
                resetSpeeds(target);
                speedChanged.remove(target.getUniqueId());
                plugin.messenger().ok(target, "player.speed.reset");
                if (!sender.equals(target)) {
                    plugin.messenger().ok(sender, "player.speed.other-reset", Messenger.p("player", target.getName()));
                }
                return;
            }
            int level = parseInt(args[0]);
            if (level < 1 || level > max) {
                plugin.messenger().error(sender, "player.speed.range", Messenger.p("max", max));
                return;
            }
            UUID targetId = target.getUniqueId();
            SpeedState original = originalSpeeds.get(targetId);
            if (original == null) {
                original = new SpeedState(target.getWalkSpeed(), target.getFlySpeed(), false, false);
            }
            originalSpeeds.put(targetId, new SpeedState(original.walkSpeed(), original.flySpeed(),
                    original.walkChanged() || !fly, original.flyChanged() || fly));
            if (fly) {
                target.setFlySpeed(0.1f + (level - 1) * 0.1f);
            } else {
                target.setWalkSpeed(0.2f + (level - 1) * (0.8f / 9f));
            }
            speedChanged.add(target.getUniqueId());
            plugin.messenger().ok(target, "player.speed.set", Messenger.p("mode", mode), Messenger.p("value", level));
            if (!sender.equals(target)) {
                plugin.messenger().ok(sender, "player.speed.other", Messenger.p("player", target.getName()),
                        Messenger.p("mode", mode), Messenger.p("value", level));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                return filter(args[0], List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "reset"));
            }
            if (args.length == 2) {
                return filter(args[1], List.of("walk", "fly"));
            }
            return args.length == 3 && sender.hasPermission("sourcecore.speed.others") ? onlineNames(sender, args[2]) : List.of();
        }
    }

    private final class RepairCommand extends SimpleCommand {
        RepairCommand() {
            super(PlayerUtilitiesModule.this.plugin, "repair", "sourcecore.repair", "fix");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            boolean all = args.length >= 1 && args[0].equalsIgnoreCase("all");
            if (all && !sender.hasPermission("sourcecore.repair.all")) {
                plugin.messenger().error(sender, "errors.no-permission");
                return;
            }
            int repaired = 0;
            PlayerInventory inv = player.getInventory();
            if (all) {
                // getStorageContents cubre inventario principal y hotbar; offhand y armadura son ranuras separadas.
                ItemStack[] storage = inv.getStorageContents();
                boolean storageChanged = false;
                for (ItemStack stack : storage) {
                    if (repair(stack)) {
                        repaired++;
                        storageChanged = true;
                    }
                }
                if (storageChanged) {
                    inv.setStorageContents(storage);
                }
                ItemStack offHand = inv.getItemInOffHand();
                if (repair(offHand)) {
                    inv.setItemInOffHand(offHand);
                    repaired++;
                }
                if (cfgBool("player-utilities.repair.include-armor", true)) {
                    ItemStack[] armor = inv.getArmorContents();
                    boolean armorChanged = false;
                    for (ItemStack stack : armor) {
                        if (repair(stack)) {
                            repaired++;
                            armorChanged = true;
                        }
                    }
                    if (armorChanged) {
                        inv.setArmorContents(armor);
                    }
                }
            } else if (repair(inv.getItemInMainHand())) {
                repaired++;
            }
            if (repaired == 0) {
                plugin.messenger().error(player, "player.repair.nothing");
            } else {
                plugin.messenger().ok(player, "player.repair.done", Messenger.p("amount", repaired));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 && sender.hasPermission("sourcecore.repair.all") ? filter(args[0], List.of("hand", "all")) : List.of();
        }

        private boolean repair(ItemStack stack) {
            if (stack == null || stack.getType().isAir()) {
                return false;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof Damageable damageable && damageable.getDamage() > 0) {
                damageable.setDamage(0);
                stack.setItemMeta(meta);
                return true;
            }
            return false;
        }
    }

    private final class MoreCommand extends SimpleCommand {
        MoreCommand() {
            super(PlayerUtilitiesModule.this.plugin, "more", "sourcecore.more");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            ItemStack hand = player.getInventory().getItemInMainHand();
            if (hand.getType().isAir()) {
                plugin.messenger().error(player, "errors.no-item");
                return;
            }
            int max = hand.getMaxStackSize();
            if (max <= 1) {
                plugin.messenger().error(player, "player.more.unstackable");
                return;
            }
            // Nunca reduz una pila anómala: /more solo completa pilas válidas que aún tienen espacio.
            if (hand.getAmount() >= max) {
                plugin.messenger().error(player, "player.more.full");
                return;
            }
            hand.setAmount(max);
            player.getInventory().setItemInMainHand(hand);
            plugin.messenger().ok(player, "player.more.done", Messenger.p("amount", max),
                    Messenger.p("item", hand.getType().name().toLowerCase(Locale.ROOT)));
        }
    }

    /** Holder del inventario de /dispose: lo que contiene se destruye al cerrarse. */
    static final class DisposeHolder implements org.bukkit.inventory.InventoryHolder {
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

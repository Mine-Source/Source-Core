package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.ShowcaseService;
import dev.sourcecore.economy.ShowcaseService.Showcase;
import dev.sourcecore.economy.ShowcaseService.Candidate;
import dev.sourcecore.economy.AuctionService;
import dev.sourcecore.economy.MarketService;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.NamespacedKey;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public final class ShowcaseModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private final Map<Long, State> states = new ConcurrentHashMap<>();
    private final Map<String, Long> lastShown = new java.util.HashMap<>();
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();
    private final Random random = new Random();
    private final NamespacedKey showcaseKey;
    private ShowcaseService service;
    private ServiceRegistry.RegistrationHandle registration;
    private BukkitTask tickTask;
    private BukkitTask validateTask;
    private boolean validating;

    private static final class State {
        private Showcase sc;
        private Candidate candidate;
        private long nextAt;
        private boolean refreshing;
        private float angle;
        private String lastText = "";
        private final Deque<String> history = new ArrayDeque<>();
        private UUID itemId;
        private UUID textId;
        private UUID interactionId;
        private State(Showcase sc) { this.sc = sc; }
        private String ref() { return candidate == null ? null : candidate.ref(); }
    }

    public ShowcaseModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
        showcaseKey = new NamespacedKey(plugin, "showcase-id");
    }

    @Override public String id() { return "showcase"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new ShowcaseService(plugin);
        registration = plugin.services().register(ShowcaseService.class, service, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 20L);
        validateTask = Bukkit.getScheduler().runTaskTimer(plugin, this::validate, 200L, 200L);
        reload();
        plugin.commands().register(id(), new ShowcaseCommand());
    }

    @Override
    public void disable() {
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        if (validateTask != null) { validateTask.cancel(); validateTask = null; }
        org.bukkit.event.HandlerList.unregisterAll(this);
        for (State state : states.values()) despawn(state);
        states.clear();
        if (registration != null) { registration.close(); registration = null; }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    public void reload() {
        service.all().whenComplete((all, failure) -> plugin.runSync(() -> {
            if (failure != null || all == null) {
                if (failure != null) plugin.getLogger().warning("Showcase reload failed: " + failure.getMessage());
                return;
            }
            Set<Long> seen = new HashSet<>();
            for (Showcase showcase : all) {
                seen.add(showcase.id());
                State state = states.get(showcase.id());
                if (state == null) states.put(showcase.id(), new State(showcase));
                else {
                    Showcase old = state.sc;
                    state.sc = showcase;
                    boolean moved = !old.world().equals(showcase.world()) || old.x() != showcase.x()
                            || old.y() != showcase.y() || old.z() != showcase.z();
                    boolean repool = !old.source().equals(showcase.source())
                            || !java.util.Objects.equals(old.market(), showcase.market())
                            || !java.util.Objects.equals(old.productIds(), showcase.productIds())
                            || !java.util.Objects.equals(old.category(), showcase.category())
                            || !old.auctionType().equals(showcase.auctionType())
                            || old.enabled() != showcase.enabled();
                    if (moved) despawn(state);
                    if (repool) { state.candidate = null; state.history.clear(); state.nextAt = 0; }
                    state.lastText = "";
                }
            }
            for (Long id : new ArrayList<>(states.keySet())) if (!seen.contains(id)) remove(id);
        }));
    }

    private void remove(long id) {
        State state = states.remove(id);
        if (state != null) despawn(state);
    }

    public void forceRotate(long id) {
        State state = states.get(id);
        if (state != null) { state.nextAt = 0; state.history.clear(); }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (State state : states.values()) {
            Showcase showcase = state.sc;
            if (!showcase.enabled()) { despawn(state); continue; }
            World world = Bukkit.getWorld(showcase.world());
            if (world == null || !world.isChunkLoaded(showcase.x() >> 4, showcase.z() >> 4)) continue;
            if (now >= state.nextAt && !state.refreshing) rotate(state);
            ensureEntities(state, world);
            spin(state);
            updateLabel(state, now);
        }
        if (lastShown.size() > 5000) {
            long cutoff = now - 86_400_000L;
            lastShown.values().removeIf(value -> value < cutoff);
        }
    }

    private void validate() {
        if (validating) return;
        Set<String> refs = new HashSet<>();
        for (State state : states.values()) if (state.ref() != null) refs.add(state.ref());
        if (refs.isEmpty()) return;
        validating = true;
        service.invalid(refs).whenComplete((bad, failure) -> plugin.runSync(() -> {
            validating = false;
            if (failure != null || bad == null || bad.isEmpty()) return;
            for (State state : states.values()) {
                if (state.ref() != null && bad.contains(state.ref())) {
                    state.candidate = null;
                    state.nextAt = 0;
                    state.lastText = "";
                }
            }
        }));
    }

    private void rotate(State state) {
        state.refreshing = true;
        Showcase showcase = state.sc;
        service.pool(showcase).whenComplete((pool, failure) -> plugin.runSync(() -> {
            state.refreshing = false;
            if (states.get(showcase.id()) != state) return;
            state.nextAt = System.currentTimeMillis() + Math.max(10, showcase.rotateSec()) * 1000L;
            if (failure != null || pool == null) { state.candidate = null; return; }
            pick(state, pool);
        }));
    }

    private void pick(State state, List<Candidate> pool) {
        Set<String> others = new HashSet<>();
        for (State candidate : states.values()) if (candidate != state && candidate.ref() != null) others.add(candidate.ref());
        List<Candidate> free = new ArrayList<>();
        for (Candidate candidate : pool) if (!others.contains(candidate.ref())) free.add(candidate);
        if (free.isEmpty()) {
            boolean stillThere = false;
            if (state.ref() != null) for (Candidate candidate : pool) {
                if (candidate.ref().equals(state.ref())) { stillThere = true; state.candidate = candidate; }
            }
            if (!stillThere) { state.candidate = null; state.lastText = ""; }
            return;
        }
        String current = state.ref();
        List<Candidate> fresh = new ArrayList<>();
        for (Candidate candidate : free) if (!state.history.contains(candidate.ref()) && !candidate.ref().equals(current)) fresh.add(candidate);
        List<Candidate> use = fresh;
        if (use.isEmpty()) for (Candidate candidate : free) if (!candidate.ref().equals(current)) use.add(candidate);
        if (use.isEmpty()) use = free;
        long minimum = Long.MAX_VALUE;
        for (Candidate candidate : use) minimum = Math.min(minimum, lastShown.getOrDefault(candidate.ref(), 0L));
        List<Candidate> ties = new ArrayList<>();
        for (Candidate candidate : use) if (lastShown.getOrDefault(candidate.ref(), 0L) == minimum) ties.add(candidate);
        Candidate chosen = ties.get(random.nextInt(ties.size()));
        if (chosen.ref().equals(current)) { state.candidate = chosen; return; }
        state.candidate = chosen;
        lastShown.put(chosen.ref(), System.currentTimeMillis());
        state.history.addLast(chosen.ref());
        int keep = Math.max(1, Math.min(5, pool.size() / 2));
        while (state.history.size() > keep) state.history.pollFirst();
        state.lastText = "";
        Entity entity = state.itemId == null ? null : Bukkit.getEntity(state.itemId);
        if (entity instanceof ItemDisplay display) display.setItemStack(stackOf(chosen));
    }

    private ItemStack stackOf(Candidate candidate) {
        if (candidate == null) return new ItemStack(Material.BARRIER);
        try {
            if (candidate.itemData() != null && !candidate.itemData().isBlank()) {
                byte[] bytes = java.util.Base64.getDecoder().decode(candidate.itemData());
                if (bytes.length > 1_048_576) throw new IllegalArgumentException("Showcase item payload too large.");
                ItemStack item = ItemStack.deserializeBytes(bytes);
                if (item != null && !item.getType().isAir()) { item.setAmount(1); return item; }
            }
        } catch (RuntimeException invalid) {
            plugin.getLogger().warning("Invalid showcase candidate item " + candidate.ref() + "; showing material fallback.");
        }
        Material material = Material.matchMaterial(candidate.material());
        return new ItemStack(material == null || !material.isItem() ? Material.BARRIER : material);
    }

    private boolean valid(UUID id) {
        if (id == null) return false;
        Entity entity = Bukkit.getEntity(id);
        return entity != null && entity.isValid();
    }

    private void ensureEntities(State state, World world) {
        if (valid(state.itemId) && valid(state.textId) && valid(state.interactionId)) return;
        despawn(state);
        Showcase showcase = state.sc;
        double x = showcase.x() + 0.5, z = showcase.z() + 0.5;
        ItemDisplay item = world.spawn(new Location(world, x, showcase.y() + 1.45, z), ItemDisplay.class, display -> {
            display.setPersistent(false);
            display.setItemStack(stackOf(state.candidate));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
            display.setBrightness(new Display.Brightness(15,15));
            display.setViewRange(0.6f);
            display.setInterpolationDuration(20);
            display.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(0f,0f,1f,0f),
                    new Vector3f(1.1f,1.1f,1.1f), new AxisAngle4f(0f,0f,1f,0f)));
        });
        TextDisplay text = world.spawn(new Location(world, x, showcase.y() + 2.1, z), TextDisplay.class, display -> {
            display.setPersistent(false);
            display.setViewRange(0.5f);
            display.setBillboard(Display.Billboard.CENTER);
        });
        Interaction hit = world.spawn(new Location(world, x, showcase.y() + 1.0, z), Interaction.class, interaction -> {
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            interaction.setInteractionWidth(0.95f);
            interaction.setInteractionHeight(1.4f);
            interaction.setResponsive(true);
            interaction.getPersistentDataContainer().set(showcaseKey, PersistentDataType.LONG, showcase.id());
        });
        state.itemId = item.getUniqueId();
        state.textId = text.getUniqueId();
        state.interactionId = hit.getUniqueId();
        state.lastText = "";
    }

    private void despawn(State state) {
        for (UUID uuid : new UUID[]{state.itemId, state.textId, state.interactionId}) {
            if (uuid == null) continue;
            Entity entity = Bukkit.getEntity(uuid);
            if (entity != null) entity.remove();
        }
        state.itemId = state.textId = state.interactionId = null;
    }

    private void spin(State state) {
        Entity entity = state.itemId == null ? null : Bukkit.getEntity(state.itemId);
        if (!(entity instanceof ItemDisplay display)) return;
        state.angle = (state.angle + 2.0943951f) % 6.2831855f;
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(20);
        display.setTransformation(new Transformation(new Vector3f(),
                new AxisAngle4f(state.angle, 0f, 1f, 0f), new Vector3f(1.1f,1.1f,1.1f),
                new AxisAngle4f(0f,0f,1f,0f)));
    }

    private void updateLabel(State state, long now) {
        Entity entity = state.textId == null ? null : Bukkit.getEntity(state.textId);
        if (!(entity instanceof TextDisplay display)) return;
        String text = state.sc.label() ? label(state, now) : "";
        if (text.equals(state.lastText)) return;
        state.lastText = text;
        if (text.isEmpty()) { display.text(Component.empty()); return; }
        display.text(LegacyComponentSerializer.legacyAmpersand().deserialize(text));
    }

    private String label(State state, long now) {
        Candidate candidate = state.candidate;
        if (candidate == null) return state.sc.source().equals(ShowcaseService.AUCTION)
                ? "§7Sin subastas\n§7disponibles" : "§7Sin productos\n§7disponibles";
        StringBuilder text = new StringBuilder("§e§l").append(candidate.name());
        if (candidate.amount() > 1) text.append(" §7x").append(candidate.amount());
        text.append('\n');
        text.append(candidate.kind().equals(ShowcaseService.AUCTION)
                ? (candidate.buyNow() ? "§7Compra ya: " : "§7Puja actual: ")
                : "§7Precio: ");
        try {
            text.append(plugin.api().economy().format(candidate.currency(), candidate.price()));
        } catch (RuntimeException invalidCurrency) {
            text.append(candidate.price()).append(" ").append(candidate.currency());
        }
        if (candidate.kind().equals(ShowcaseService.AUCTION)) {
            text.append('\n').append("§8Termina en ").append(duration(Math.max(0L, candidate.endsAt() - now)));
        } else text.append('\n').append("§8Tienda");
        text.append('\n').append("§a▸ Clic para ver");
        return text.toString();
    }

    private String duration(long millis) {
        long seconds = millis / 1000L;
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long rest = seconds % 60L;
        if (hours > 0) return hours + "h " + minutes + "m";
        if (minutes > 0) return minutes + "m " + rest + "s";
        return rest + "s";
    }

    @EventHandler
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Interaction interaction)) return;
        Long id = interaction.getPersistentDataContainer().get(showcaseKey, PersistentDataType.LONG);
        if (id == null) return;
        event.setCancelled(true);
        click(event.getPlayer(), id);
    }

    @EventHandler
    public void onHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player) || !(event.getEntity() instanceof Interaction interaction)) return;
        Long id = interaction.getPersistentDataContainer().get(showcaseKey, PersistentDataType.LONG);
        if (id == null) return;
        event.setCancelled(true);
        click(player, id);
    }

    private void click(Player player, long id) {
        long now = System.currentTimeMillis();
        if (now - cooldowns.getOrDefault(player.getUniqueId(), 0L) < 750L) return;
        cooldowns.put(player.getUniqueId(), now);
        service.get(id).thenCompose(showcase -> {
            if (showcase == null || !showcase.enabled()) return CompletableFuture.completedFuture(null);
            return service.pool(showcase).thenApply(pool -> new Object[]{showcase, pool});
        }).whenComplete((result, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null || result == null) {
                player.sendMessage(Component.text("No se pudo abrir esta vitrina.", NamedTextColor.RED));
                return;
            }
            Showcase showcase = (Showcase) result[0];
            @SuppressWarnings("unchecked")
            List<Candidate> pool = (List<Candidate>) result[1];
            State state = states.get(id);
            Candidate chosen = state == null ? null : state.candidate;
            if (chosen == null) {
                player.sendMessage(Component.text("Esta vitrina todavía no tiene artículos disponibles.", NamedTextColor.GRAY));
                return;
            }
            player.sendMessage(Component.text(chosen.name() + " · " + chosen.price() + " " + chosen.currency(),
                    NamedTextColor.GOLD));
            if (chosen.kind().equals(ShowcaseService.AUCTION)) {
                player.sendMessage(Component.text("Abriendo la casa de subastas...", NamedTextColor.YELLOW));
                player.performCommand("ah gui");
            } else {
                player.sendMessage(Component.text("Abriendo el mercado...", NamedTextColor.YELLOW));
                player.performCommand("market " + chosen.market());
            }
        }));
    }

    private final class ShowcaseCommand extends SimpleCommand {
        ShowcaseCommand() { super(plugin, "showcase", "sourcecore.economy.showcase.admin"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || "list".equalsIgnoreCase(args[0])) {
                list(sender);
                return;
            }
            if ("create".equalsIgnoreCase(args[0])) { create(sender,args); return; }
            if ("remove".equalsIgnoreCase(args[0]) && args.length == 2) {
                long id=parseLong(args[1]);
                if(id<=0){usage(sender);return;}
                service.delete(id).whenComplete((removed,failure)->plugin.runSync(()->{
                    if(failure!=null) error(sender,failure);
                    else if(Boolean.TRUE.equals(removed)){remove(id); sender.sendMessage(Component.text("Vitrina eliminada.",NamedTextColor.GREEN));}
                    else sender.sendMessage(Component.text("Vitrina no encontrada.",NamedTextColor.RED));
                }));
                return;
            }
            if ("refresh".equalsIgnoreCase(args[0])) {
                if(args.length==1) states.keySet().forEach(ShowcaseModule.this::forceRotate);
                else service.find(args[1]).whenComplete((sc,failure)->plugin.runSync(()->{
                    if(failure!=null)error(sender,failure);
                    else if(sc==null)sender.sendMessage(Component.text("Vitrina no encontrada.",NamedTextColor.RED));
                    else {forceRotate(sc.id());sender.sendMessage(Component.text("Rotación actualizada.",NamedTextColor.GREEN));}
                }));
                return;
            }
            if ("reload".equalsIgnoreCase(args[0])) { reload(); sender.sendMessage(Component.text("Vitrinas recargadas.",NamedTextColor.GREEN)); return; }
            if ("tp".equalsIgnoreCase(args[0]) && args.length==2) {
                Player player=requirePlayer(sender); if(player==null)return;
                service.find(args[1]).whenComplete((sc,failure)->plugin.runSync(()->{
                    if(failure!=null)error(sender,failure);
                    else if(sc==null)sender.sendMessage(Component.text("Vitrina no encontrada.",NamedTextColor.RED));
                    else {
                        World world=Bukkit.getWorld(sc.world());
                        if(world==null)sender.sendMessage(Component.text("El mundo no está cargado.",NamedTextColor.RED));
                        else {player.teleport(new Location(world,sc.x()+0.5,sc.y()+1,sc.z()+0.5));}
                    }
                }));
                return;
            }
            if ("set".equalsIgnoreCase(args[0]) && args.length>=4) {
                long id=parseLong(args[1]); if(id<=0){usage(sender);return;}
                service.set(id,args[2].toLowerCase(Locale.ROOT),String.join(" ",java.util.Arrays.copyOfRange(args,3,args.length)))
                        .whenComplete((ignored,failure)->plugin.runSync(()->{
                            if(failure!=null)error(sender,failure);
                            else {reload();sender.sendMessage(Component.text("Vitrina actualizada.",NamedTextColor.GREEN));}
                        }));
                return;
            }
            usage(sender);
        }
        private void list(CommandSender sender) {
            service.all().whenComplete((all,failure)->plugin.runSync(()->{
                if(failure!=null){error(sender,failure);return;}
                sender.sendMessage(Component.text("Vitrinas: "+all.size(),NamedTextColor.GOLD));
                for(Showcase sc:all)sender.sendMessage(Component.text(
                        "#"+sc.id()+" "+sc.name()+" · "+sc.source()+" · "+sc.world()+" "+sc.x()+","+sc.y()+","+sc.z()
                                +" · "+(sc.enabled()?"on":"off"),NamedTextColor.YELLOW));
            }));
        }
        private void create(CommandSender sender,String[] args) {
            Player player=requirePlayer(sender); if(player==null)return;
            if(args.length<2){usage(sender);return;}
            String source="auction".equalsIgnoreCase(args[1])?"AUCTION"
                    :"shop".equalsIgnoreCase(args[1])?"SHOP":null;
            if(source==null){usage(sender);return;}
            String market=source.equals("SHOP")&&args.length>2?args[2]:null;
            int rotate=60;
            if(args.length>3)try{rotate=Integer.parseInt(args[3]);}catch(NumberFormatException ignored){}
            Block block=player.getTargetBlockExact(6);
            if(block==null||block.isEmpty()||block.isLiquid()){player.sendMessage(Component.text("Mira a un bloque válido.",NamedTextColor.RED));return;}
            service.create(player.getName(),block.getWorld().getName(),block.getX(),block.getY(),block.getZ(),source,market,rotate)
                    .whenComplete((id,failure)->plugin.runSync(()->{
                        if(failure!=null)error(sender,failure);
                        else {reload();sender.sendMessage(Component.text("Vitrina creada #"+id+".",NamedTextColor.GREEN));}
                    }));
        }
        private void error(CommandSender sender,Throwable failure) {
            Throwable cause=failure;while(cause.getCause()!=null&&cause.getCause()!=cause)cause=cause.getCause();
            sender.sendMessage(Component.text("Error: "+(cause.getMessage()==null?cause.getClass().getSimpleName():cause.getMessage()),NamedTextColor.RED));
        }
        private long parseLong(String raw){try{return Long.parseLong(raw);}catch(NumberFormatException e){return -1;}}
    }
}

package dev.sourcecore.games.menu;

import dev.sourcecore.games.SourceGamesRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Motor de menús: construye botones con textos del idioma, iconos o cabezas, y despacha los clics. */
public final class MenuService implements Listener {

    private static final Pattern SKIN_URL = Pattern.compile("\"SKIN\"\\s*:\\s*\\{\\s*\"url\"\\s*:\\s*\"([^\"]+)\"");

    private final SourceGamesRuntime plugin;
    private final AdminMenu admin;
    private YamlConfiguration menuConfig;

    public MenuService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.admin = new AdminMenu(plugin, this);
        reload();
    }

    public void reload() {
        menuConfig = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "menus.yml"));
    }

    // ---------- Menú del jugador ----------

    public void openMain(Player p) {
        ConfigurationSection root = menuConfig.getConfigurationSection("main");
        if (root == null) return;
        MenuHolder holder = newMenu(plugin.messages().raw("gui.main.title"), root.getInt("rows", 3));
        ConfigurationSection items = root.getConfigurationSection("items");
        if (items != null) {
            Object[] kv = stateKeys(p);
            for (String id : items.getKeys(false)) {
                ConfigurationSection def = items.getConfigurationSection(id);
                if (def == null) continue;
                int slot = def.getInt("slot", -1);
                if (slot < 0 || slot >= holder.getInventory().getSize()) continue;
                String key = "gui.main." + id;
                ItemStack base = fromSection(def, Material.STONE);
                holder.getInventory().setItem(slot, decorate(base, plugin.messages().raw(key + ".name"),
                        plugin.messages().list(key + ".lore"), kv));
                Consumer<Player> action = mainAction(id);
                if (action != null) holder.on(slot, action);
            }
        }
        p.openInventory(holder.getInventory());
    }

    private Consumer<Player> mainAction(String id) {
        return switch (id) {
            case "catalog" -> this::openGameCatalog;
            case "join" -> pl -> plugin.events().join(pl);
            case "leave" -> pl -> plugin.events().leave(pl);
            case "lobby" -> pl -> {
                if (!plugin.sendToGlobalLobby(pl)) plugin.messages().send(pl, "no-global-lobby");
            };
            case "top" -> pl -> pl.performCommand("games top");
            case "profile" -> pl -> pl.performCommand("games profile");
            default -> null;
        };
    }

    /** Public catalogue of enabled modes; selecting one starts sign-ups in a ready arena. */
    public void openGameCatalog(Player player) {
        List<String> ids = plugin.games().enabledIds();
        if (ids.isEmpty()) {
            plugin.messages().send(player, "cmd.no-games-available");
            return;
        }
        MenuHolder holder = newMenu(plugin.messages().raw("gui.catalog.title"), 3);
        List<String> lore = plugin.messages().list("gui.catalog.game.lore");
        java.util.Map<String, Material> defaults = java.util.Map.of(
                "sumo", Material.SLIME_BLOCK, "knockback", Material.BLAZE_ROD,
                "boxing", Material.LEATHER_CHESTPLATE, "parkour", Material.FEATHER,
                "dropper", Material.ANVIL, "tntrun", Material.TNT,
                "spleef", Material.DIAMOND_SHOVEL, "blockparty", Material.WHITE_WOOL);
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 22};
        for (int index = 0; index < ids.size() && index < slots.length; index++) {
            String id = ids.get(index);
            Material fallback = defaults.getOrDefault(id, Material.NETHER_STAR);
            String name = plugin.games().config(id).getString("name", plugin.games().plainName(id));
            ItemStack item = icon("catalog." + id, fallback);
            holder.getInventory().setItem(slots[index],
                    decorate(item, name, lore, "game", plugin.games().plainName(id)));
            holder.on(slots[index], p -> {
                p.closeInventory();
                if (!plugin.events().startForGame(id)) plugin.messages().send(p, "cmd.game-unavailable");
            });
        }
        player.openInventory(holder.getInventory());
    }

    public void openAdmin(Player p) {
        if (!p.hasPermission("sourcecore.games.admin")) {
            plugin.messages().send(p, "no-permission");
            return;
        }
        admin.openHome(p);
    }

    // ---------- Construcción de menús ----------

    /** Menú vacío con relleno. title es texto MiniMessage ya resuelto o con placeholders en kv. */
    public MenuHolder newMenu(String title, int rows, Object... kv) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, rows * 9, plugin.messages().parse(title, kv));
        holder.setInventory(inv);
        ItemStack pane = item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, pane);
        return holder;
    }

    /** Menú de administración: cada clic vuelve a comprobar el permiso. */
    public MenuHolder newAdminMenu(String title, int rows, Object... kv) {
        MenuHolder holder = newMenu(title, rows, kv);
        holder.setAdminOnly(true);
        return holder;
    }

    public void show(Player p, MenuHolder holder) {
        p.openInventory(holder.getInventory());
    }

    public void button(MenuHolder h, int slot, ItemStack item, Consumer<Player> action) {
        h.getInventory().setItem(slot, item);
        h.on(slot, action);
    }

    public void button(MenuHolder h, int slot, ItemStack item, Consumer<Player> left, Consumer<Player> right) {
        h.getInventory().setItem(slot, item);
        h.on(slot, left, right);
    }

    /** Botón con nombre y lore del idioma: claves <key>.name y <key>.lore. Respeta buttons en menu.yml. */
    public ItemStack keyed(Material def, String key, Object... kv) {
        return decorate(icon(key, def), plugin.messages().raw(key + ".name"), plugin.messages().list(key + ".lore"), kv);
    }

    /** Botón con nombre del idioma y lore construido en código (líneas de texto por clave). */
    public ItemStack dynamic(Material def, String key, List<String> lore, Object... kv) {
        return decorate(icon(key, def), plugin.messages().raw(key + ".name"), lore, kv);
    }

    /** Botón con nombre y lore explícitos que también respeta gui-icons (clave del icono). */
    public ItemStack customItem(Material def, String iconKey, String name, List<String> lore, Object... kv) {
        return decorate(icon(iconKey, def), name, lore, kv);
    }

    /** Ítem simple con textos ya listos. */
    public ItemStack item(Material material, String name, List<String> lore, Object... kv) {
        return decorate(new ItemStack(material), name, lore, kv);
    }

    /** Texto del idioma sin etiquetas, útil como valor de placeholder. */
    public String plainRaw(String key) {
        return plugin.messages().plain(plugin.messages().raw(key));
    }

    private ItemStack decorate(ItemStack base, String name, List<String> lore, Object... kv) {
        ItemMeta meta = base.getItemMeta();
        meta.displayName(plugin.messages().parse("<!italic>" + name, kv));
        List<Component> lines = new ArrayList<>();
        for (String line : lore) {
            lines.add(plugin.messages().parse("<!italic>" + line, kv).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lines);
        base.setItemMeta(meta);
        return base;
    }

    /** Icono de un botón: menu.yml -> buttons.<pantalla>.<botón> (la clave gui.admin.x se lee como admin.x). */
    private ItemStack icon(String key, Material def) {
        return fromSection(menuConfig.getConfigurationSection("buttons." + key.replaceFirst("^gui\\.", "")), def);
    }

    /** Icono desde una sección de menu.yml: texture (cabeza) tiene prioridad sobre material. */
    private ItemStack fromSection(ConfigurationSection s, Material def) {
        if (s != null) {
            String texture = s.getString("texture", "");
            if (texture != null && !texture.isBlank()) return head(texture.trim());
            Material m = Material.matchMaterial(s.getString("material", ""));
            if (m != null) return new ItemStack(m);
        }
        return new ItemStack(def);
    }

    /**
     * Cabeza con textura. El valor es el base64 de la textura de Minecraft
     * (el JSON con "textures" -> "SKIN" -> "url"). Si el valor no es válido, se usa una cabeza genérica.
     */
    public ItemStack head(String base64) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        if (!(item.getItemMeta() instanceof SkullMeta skull)) return item;
        try {
            String json = new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
            Matcher m = SKIN_URL.matcher(json);
            if (m.find()) {
                PlayerProfile profile = Bukkit.createProfile(
                        UUID.nameUUIDFromBytes(base64.getBytes(StandardCharsets.UTF_8)), "SourceGames");
                profile.getTextures().setSkin(new URL(m.group(1)));
                skull.setOwnerProfile(profile);
            }
        } catch (IllegalArgumentException | MalformedURLException ex) {
            plugin.getLogger().warning("Textura de cabeza inválida en menu.yml: " + ex.getMessage());
        }
        item.setItemMeta(skull);
        return item;
    }

    private Object[] stateKeys(Player p) {
        var events = plugin.events();
        return new Object[]{
                "player", p.getName(),
                "game", events.plainGameName(),
                "phase", plugin.messages().raw("phase." + events.phase().name().toLowerCase()),
                "count", events.participantCount(),
                "max", events.maxPlayers(),
                "seconds", events.secondsLeft()
        };
    }

    // ---------- Clics ----------

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof MenuHolder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!p.hasPermission("sourcecore.games.use")) {
            p.closeInventory();
            return;
        }
        if (h.adminOnly() && !p.hasPermission("sourcecore.games.admin")) {
            p.closeInventory();
            return;
        }
        if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        MenuHolder.Click click = h.at(e.getSlot());
        if (click == null) return;
        Consumer<Player> action = e.isRightClick() ? click.right() : click.left();
        if (action != null) action.accept(p);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }
}

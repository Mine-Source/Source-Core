package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Level;

/** Base de todos los menús de SourceCore. */
public abstract class Menu implements InventoryHolder {

    private static final Set<String> WARNED_LAYOUT_SLOTS = ConcurrentHashMap.newKeySet();

    protected final SourceCorePlugin plugin;
    protected final Player viewer;
    private final int rows;
    private final Map<Integer, MenuItem> items = new HashMap<>();
    private final Map<ItemStack, Ref> iconKeys = new IdentityHashMap<>();
    /** Primer slot desde el que se rellenan los huecos libres tras construir y decorar; -1 = sin relleno. */
    private int fillFrom = -1;
    private Inventory inventory;

    /** Identificador estable de un elemento y, opcionalmente, el de su grupo (todas las entradas de una lista). */
    private record Ref(String id, String group) {
    }

    protected Menu(SourceCorePlugin plugin, Player viewer, int rows) {
        this(plugin, viewer, rows, true);
    }

    /** {@code customRows=false} para menús de tamaño fijo (paginados) cuyo número de filas no se puede cambiar. */
    protected Menu(SourceCorePlugin plugin, Player viewer, int rows, boolean customRows) {
        this.plugin = plugin;
        this.viewer = viewer;
        int wanted = rows;
        if (customRows) {
            ConfigurationSection layout = plugin.configs().get("menus.yml").getConfigurationSection("menus." + idOf(getClass()));
            if (layout != null) {
                wanted = layout.getInt("rows", rows);
            }
        }
        this.rows = Math.max(1, Math.min(6, wanted));
    }

    /** Identificador del menú en menus.yml: nombre de la clase sin "Menu" y en minúsculas (SetupWizard = wizard). */
    private static String idOf(Class<?> type) {
        String name = type.getSimpleName();
        if (name.equals("SetupWizard")) {
            return "wizard";
        }
        if (name.endsWith("Menu") && name.length() > 4) {
            name = name.substring(0, name.length() - 4);
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /** Identificador de este menú en menus.yml. */
    public final String menuId() {
        return idOf(getClass());
    }

    private ConfigurationSection layout() {
        return plugin.configs().get("menus.yml").getConfigurationSection("menus." + menuId());
    }

    /** Identificador de un elemento: su clave de idioma sin "gui." y con guiones (gui.tools.cleanup = tools-cleanup). */
    static String elementId(String key) {
        String id = key.startsWith("gui.") ? key.substring(4) : key;
        return id.replace('.', '-');
    }

    private ConfigurationSection element(String key) {
        return elementById(elementId(key));
    }

    private ConfigurationSection elementById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        ConfigurationSection layout = layout();
        return layout == null ? null : layout.getConfigurationSection("items." + id);
    }

    /** Normaliza un identificador dinámico (archivo, módulo, idioma) para usarlo como clave YAML. */
    static String safeId(String raw) {
        StringBuilder out = new StringBuilder();
        for (char c : raw.toLowerCase(Locale.ROOT).toCharArray()) {
            out.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' ? c : '_');
        }
        return out.toString();
    }

    private static Boolean flag(ConfigurationSection own, ConfigurationSection group, String path) {
        if (own != null && own.isBoolean(path)) {
            return own.getBoolean(path);
        }
        if (group != null && group.isBoolean(path)) {
            return group.getBoolean(path);
        }
        return null;
    }

    private static Material materialOf(ConfigurationSection own, ConfigurationSection group) {
        for (ConfigurationSection section : new ConfigurationSection[]{own, group}) {
            if (section == null) {
                continue;
            }
            Material custom = Material.matchMaterial(section.getString("material", ""));
            if (custom != null && custom.isItem() && !custom.isAir()) {
                return custom;
            }
        }
        return null;
    }

    protected abstract Component title();

    /** Rellena los elementos del menú mediante {@link #set}. */
    protected abstract void build();

    protected Messenger msg() {
        return plugin.messenger();
    }

    public void open() {
        inventory = Bukkit.createInventory(this, rows * 9, Platform.legacy(resolvedTitle()));
        render();
        viewer.openInventory(inventory);
        msg().sound(viewer, Sound.UI_BUTTON_CLICK, 0.4f, 1.3f);
    }

    /** Vuelve a dibujar el contenido sin cerrar el inventario. */
    public void refresh() {
        if (inventory == null) {
            return;
        }
        render();
        viewer.updateInventory();
    }

    /**
     * Reconstruye el inventario con el título actual y conserva el estado del mismo menú.
     * Útil para asistentes o páginas cuyo título cambia al navegar.
     */
    protected final void refreshTitle() {
        if (inventory == null) {
            return;
        }
        inventory = Bukkit.createInventory(this, rows * 9, Platform.legacy(resolvedTitle()));
        render();
        viewer.openInventory(inventory);
    }

    /** El título puede cambiarse en menus.yml con otra clave de idioma (menus.<id>.title). */
    private Component resolvedTitle() {
        ConfigurationSection layout = layout();
        String key = layout == null ? null : layout.getString("title");
        if (key != null && !key.isBlank() && plugin.localization().raw(msg().language(viewer), key) != null) {
            return msg().component(viewer, key);
        }
        return title();
    }

    private void render() {
        items.clear();
        iconKeys.clear();
        fillFrom = -1;
        inventory.clear();
        build();       // 1. botones
        decorate();    // 2. decoraciones de menus.yml (solo huecos libres)
        fill();        // 3. relleno de los huecos que sigan libres
        for (Map.Entry<Integer, MenuItem> entry : items.entrySet()) {
            inventory.setItem(entry.getKey(), entry.getValue().stack());
        }
    }

    protected final void set(int slot, ItemStack stack, MenuItem.ClickHandler handler) {
        if (stack == null) {
            return;
        }
        int target = slot;
        Ref ref = iconKeys.remove(stack);
        if (ref != null) {
            ConfigurationSection own = elementById(ref.id());
            ConfigurationSection group = elementById(ref.group());
            Boolean visible = flag(own, group, "visible");
            if (visible != null && !visible) {
                return;
            }
            if (own != null) {
                target = own.getInt("slot", slot);
            }
        }
        String elementId = ref == null ? "manual" : ref.id();
        if (target < 0 || target >= rows * 9) {
            if (slot >= 0 && slot < rows * 9 && !items.containsKey(slot)) {
                warnLayoutSlot(elementId, target, slot, "fuera del tamaño del menú");
                target = slot;
            } else {
                warnLayoutSlot(elementId, target, -1, "fuera del tamaño y sin slot alternativo libre");
                return;
            }
        }
        if (items.containsKey(target)) {
            if (slot >= 0 && slot < rows * 9 && slot != target && !items.containsKey(slot)) {
                warnLayoutSlot(elementId, target, slot, "colisiona con otro botón");
                target = slot;
            } else {
                warnLayoutSlot(elementId, target, -1, "colisiona y no hay slot alternativo libre");
                return;
            }
        }
        items.put(target, new MenuItem(stack, handler));
    }

    private void warnLayoutSlot(String elementId, int configuredSlot, int fallbackSlot, String reason) {
        String warningKey = menuId() + ":" + configuredSlot + ":" + fallbackSlot;
        if (WARNED_LAYOUT_SLOTS.add(warningKey)) {
            String fallback = fallbackSlot >= 0 ? " Se usará el slot original " + fallbackSlot + "." : " El botón se omitirá.";
            plugin.getLogger().warning("menus.yml: slot inválido para " + menuId() + "/" + elementId
                    + " (" + configuredSlot + "): " + reason + "." + fallback);
        }
    }

    /** Elementos decorativos de menus.yml (menus.<id>.decorations): solo ocupan huecos libres. */
    private void decorate() {
        ConfigurationSection layout = layout();
        if (layout == null) {
            return;
        }
        for (Map<?, ?> entry : layout.getMapList("decorations")) {
            Object slotValue = entry.get("slot");
            Object materialValue = entry.get("material");
            if (!(slotValue instanceof Number number) || materialValue == null) {
                continue;
            }
            int slot = number.intValue();
            Material material = Material.matchMaterial(materialValue.toString());
            if (slot < 0 || slot >= rows * 9 || items.containsKey(slot) || material == null || !material.isItem()) {
                continue;
            }
            ItemBuilder builder = ItemBuilder.of(material).name(Component.empty());
            Object nameKey = entry.get("name");
            if (nameKey != null && plugin.localization().raw(msg().language(viewer), nameKey + ".name") != null) {
                builder.name(msg().item(viewer, nameKey + ".name"));
                if (plugin.localization().raw(msg().language(viewer), nameKey + ".lore") != null) {
                    builder.lore(msg().itemLines(viewer, nameKey + ".lore"));
                }
            }
            items.put(slot, new MenuItem(builder.build(), null));
        }
    }

    protected final void set(int slot, ItemStack stack) {
        set(slot, stack, null);
    }

    protected final int size() {
        return rows * 9;
    }

    protected final boolean isEmpty(int slot) {
        return !items.containsKey(slot);
    }

    /** Pide rellenar todos los huecos libres; se hace al final del render, después de las decoraciones. */
    protected final void fillEmpty() {
        fillEmpty(0);
    }

    /** Pide rellenar los huecos libres desde {@code from} (p. ej. solo la fila inferior de un menú paginado). */
    protected final void fillEmpty(int from) {
        fillFrom = Math.max(0, from);
    }

    private void fill() {
        if (fillFrom < 0) {
            return;
        }
        ItemStack filler = filler();
        if (filler.getType().isAir()) {
            return;
        }
        for (int slot = fillFrom; slot < rows * 9; slot++) {
            if (!items.containsKey(slot)) {
                items.put(slot, new MenuItem(filler.clone(), null));
            }
        }
    }

    /** Material de relleno: {@code menus.<id>.filler} (false = sin relleno) o el global {@code style.filler}. */
    protected final ItemStack filler() {
        var config = plugin.configs().get("menus.yml");
        String name = config.getString("style.filler", "GRAY_STAINED_GLASS_PANE");
        ConfigurationSection layout = layout();
        if (layout != null && layout.contains("filler")) {
            if (layout.isBoolean("filler")) {
                if (!layout.getBoolean("filler")) {
                    return new ItemStack(Material.AIR);
                }
            } else {
                name = layout.getString("filler", name);
            }
        }
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isItem() || material.isAir()) {
            material = Material.GRAY_STAINED_GLASS_PANE;
        }
        return ItemBuilder.of(material).name(Component.empty()).build();
    }

    /**
     * Icono localizado: nombre en {@code key.name}, lore en {@code key.lore}. En menus.yml cada elemento
     * ({@code menus.<id>.items.<elemento>}) puede cambiar el material ({@code material}), la clave de idioma
     * ({@code lang}), el brillo ({@code glow}), el slot ({@code slot}) y la visibilidad ({@code visible}).
     */
    protected final ItemStack icon(Material material, String key, TagResolver... resolvers) {
        return build(material, null, key, resolvers);
    }

    protected final ItemStack iconGlow(Material material, boolean glow, String key, TagResolver... resolvers) {
        return build(material, glow, key, resolvers);
    }

    /**
     * Aplica la personalización de menus.yml a un objeto construido a mano. {@code id} identifica un elemento
     * concreto ({@code menus.<menú>.items.<id>}) y {@code group} a todos los de su tipo (módulos, perfiles, idiomas...);
     * el elemento concreto manda sobre el grupo. Admite material, brillo, visibilidad y (solo el concreto) slot.
     */
    protected final ItemStack styled(String id, String group, ItemBuilder builder) {
        String safe = id == null ? null : safeId(id);
        String safeGroup = group == null ? null : safeId(group);
        ConfigurationSection own = elementById(safe);
        ConfigurationSection grp = elementById(safeGroup);
        Material custom = materialOf(own, grp);
        if (custom != null) {
            builder.material(custom);
        }
        Boolean glow = flag(own, grp, "glow");
        if (glow != null) {
            builder.glow(glow);
        }
        ItemStack stack = builder.build();
        iconKeys.put(stack, new Ref(safe, safeGroup));
        return stack;
    }

    protected final ItemStack styled(String id, ItemBuilder builder) {
        return styled(id, null, builder);
    }

    /**
     * Clave de idioma efectiva de un elemento: la de {@code lang} en menus.yml si existe y tiene todos los
     * sufijos pedidos ({@code .name} por defecto); si no, {@code defaultKey}.
     */
    protected final String langKey(String id, String group, String defaultKey, String... suffixes) {
        String[] required = suffixes.length == 0 ? new String[]{".name"} : suffixes;
        for (ConfigurationSection section : new ConfigurationSection[]{
                elementById(id == null ? null : safeId(id)), elementById(group == null ? null : safeId(group))}) {
            if (section == null) {
                continue;
            }
            String lang = section.getString("lang", "");
            if (lang.isBlank()) {
                continue;
            }
            boolean complete = true;
            for (String suffix : required) {
                if (plugin.localization().raw(msg().language(viewer), lang + suffix) == null) {
                    complete = false;
                    break;
                }
            }
            if (complete) {
                return lang;
            }
        }
        return defaultKey;
    }

    private ItemStack build(Material material, Boolean glow, String key, TagResolver... resolvers) {
        ConfigurationSection element = element(key);
        Material finalMaterial = material;
        String finalKey = key;
        Boolean finalGlow = glow;
        if (element != null) {
            Material custom = Material.matchMaterial(element.getString("material", ""));
            if (custom != null && custom.isItem() && !custom.isAir()) {
                finalMaterial = custom;
            }
            String lang = element.getString("lang", "");
            if (!lang.isBlank()) {
                String locale = msg().language(viewer);
                boolean complete = plugin.localization().raw(locale, lang + ".name") != null;
                if (complete && plugin.localization().raw(locale, finalKey + ".lore") != null) {
                    complete = plugin.localization().raw(locale, lang + ".lore") != null;
                }
                if (complete) {
                    finalKey = lang;
                }
            }
            if (element.isBoolean("glow")) {
                finalGlow = element.getBoolean("glow");
            }
        }
        ItemBuilder builder = ItemBuilder.of(finalMaterial).name(msg().item(viewer, finalKey + ".name", resolvers));
        if (finalGlow != null) {
            builder.glow(finalGlow);
        }
        if (plugin.localization().raw(msg().language(viewer), finalKey + ".lore") != null) {
            builder.lore(msg().itemLines(viewer, finalKey + ".lore", resolvers));
        }
        ItemStack stack = builder.build();
        iconKeys.put(stack, new Ref(elementId(key), null));
        return stack;
    }

    protected final void backButton(int slot, Supplier<Menu> parent) {
        set(slot, icon(Material.ARROW, "gui.common.back"), click -> {
            Menu menu = parent.get();
            if (menu != null) {
                menu.open();
            } else {
                viewer.closeInventory();
            }
        });
    }

    protected final void closeButton(int slot) {
        set(slot, icon(Material.BARRIER, "gui.common.close"), click -> viewer.closeInventory());
    }

    final void handleClick(MenuItem.MenuClick click) {
        MenuItem item = items.get(click.slot());
        if (item == null || item.handler() == null) {
            return;
        }
        try {
            item.handler().click(click);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "Error en un clic de menú (" + getClass().getSimpleName() + ")", ex);
            msg().error(viewer, "errors.internal");
        }
        if (inventory != null && viewer.getOpenInventory().getTopInventory().getHolder() == this) {
            msg().sound(viewer, Sound.UI_BUTTON_CLICK, 0.3f, 1.5f);
        }
    }

    /** Se invoca cuando el jugador cierra el menú. */
    protected void onClose() {
    }

    final void handleClose() {
        try {
            onClose();
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Error al cerrar el menú " + getClass().getSimpleName(), ex);
        }
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public Player viewer() {
        return viewer;
    }

    /** Utilidad para reabrir este mismo menú. */
    public void reopen() {
        open();
    }

    /** ¿Tiene un elemento en el slot? */
    public boolean hasItemAt(int slot) {
        return items.containsKey(slot);
    }
}

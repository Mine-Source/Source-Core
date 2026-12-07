package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.limits.RedstoneLimiterModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Editor visual de regiones 3D del RedstoneLimiter. */
public final class RedstoneRegionsMenu extends PagedMenu<String> {

    private static final String FILE = "limits.yml";
    private static final String ROOT = "redstone-limiter.regions";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final String[] COORDINATES = {
            "min-x", "min-y", "min-z", "max-x", "max-y", "max-z"
    };

    public RedstoneRegionsMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.redstone-regions.title");
    }

    @Override
    protected List<String> entries() {
        ConfigurationSection section = cfg().getConfigurationSection(ROOT);
        return section == null ? new ArrayList<>() : new ArrayList<>(section.getKeys(false));
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(String id) {
        return id + " " + cfg().getString(ROOT + "." + id + ".world", "");
    }

    @Override
    protected ItemStack icon(String id) {
        String path = ROOT + "." + id;
        return styled(null, "region", ItemBuilder.of(Material.BEACON)
                .name(msg().item(viewer, "gui.redstone-regions.entry.name", Messenger.p("region", id)))
                .lore(msg().itemLines(viewer, "gui.redstone-regions.entry.lore",
                        Messenger.p("world", cfg().getString(path + ".world", "?")),
                        Messenger.p("min-x", cfg().getInt(path + ".bounds.min-x")),
                        Messenger.p("min-y", cfg().getInt(path + ".bounds.min-y")),
                        Messenger.p("min-z", cfg().getInt(path + ".bounds.min-z")),
                        Messenger.p("max-x", cfg().getInt(path + ".bounds.max-x")),
                        Messenger.p("max-y", cfg().getInt(path + ".bounds.max-y")),
                        Messenger.p("max-z", cfg().getInt(path + ".bounds.max-z")),
                        Messenger.p("blocked", plugin.modules().active(RedstoneLimiterModule.class) == null ? 0L
                                : plugin.modules().active(RedstoneLimiterModule.class).blockedByRegion().getOrDefault(id, 0L)))));
    }

    @Override
    protected void onSelect(String id, MenuItem.MenuClick click) {
        if (click.isRight()) {
            confirmDelete(id);
        } else if (click.isShift()) {
            String worldName = cfg().getString(ROOT + "." + id + ".world", "");
            World world = org.bukkit.Bukkit.getWorld(worldName);
            if (world == null) {
                msg().error(viewer, "commands.sourcecore.world-unknown", Messenger.p("world", worldName));
                return;
            }
            askBounds(id, world, readBounds(id), 0);
        } else {
            new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.REDSTONE_REGION, id,
                    () -> new RedstoneRegionsMenu(plugin, viewer)).open();
        }
    }

    @Override
    protected void extraButtons() {
        set(51, icon(Material.LIME_DYE, "gui.redstone-regions.add"), click -> createRegion());
        set(52, icon(Material.BOOK, "gui.redstone-regions.help"));
    }

    private void createRegion() {
        if (entries().size() >= 128) {
            msg().error(viewer, "gui.redstone-regions.limit-reached", Messenger.p("limit", 128));
            return;
        }
        plugin.menus().input().prompt(viewer, "gui.redstone-regions.prompt-name", text -> {
            String id = text.trim();
            if (!SAFE_ID.matcher(id).matches()) {
                msg().error(viewer, "gui.redstone-regions.invalid-name");
                open();
                return;
            }
            if (cfg().get(ROOT + "." + id) != null) {
                msg().error(viewer, "gui.redstone-regions.exists", Messenger.p("region", id));
                open();
                return;
            }
            SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world", menu(), world ->
                    askBounds(id, world, new int[6], 0)).open();
        }, this::open);
    }

    private Supplier<dev.sourcecore.gui.Menu> menu() {
        return () -> new RedstoneRegionsMenu(plugin, viewer);
    }

    private int[] readBounds(String id) {
        String path = ROOT + "." + id + ".bounds.";
        return new int[] {
                cfg().getInt(path + "min-x"), cfg().getInt(path + "min-y"), cfg().getInt(path + "min-z"),
                cfg().getInt(path + "max-x"), cfg().getInt(path + "max-y"), cfg().getInt(path + "max-z")
        };
    }

    private void askBounds(String id, World world, int[] values, int index) {
        if (index >= COORDINATES.length) {
            // Normaliza antes de validar Y: el usuario puede introducir los extremos en cualquier orden.
            int[] normalized = {
                    Math.min(values[0], values[3]), Math.min(values[1], values[4]), Math.min(values[2], values[5]),
                    Math.max(values[0], values[3]), Math.max(values[1], values[4]), Math.max(values[2], values[5])
            };
            if (normalized[1] < world.getMinHeight() || normalized[1] >= world.getMaxHeight()
                    || normalized[4] < world.getMinHeight() || normalized[4] >= world.getMaxHeight()) {
                msg().error(viewer, "gui.redstone-regions.invalid-y",
                        Messenger.p("min", world.getMinHeight()), Messenger.p("max", world.getMaxHeight() - 1));
                open();
                return;
            }
            String path = ROOT + "." + id;
            cfg().set(path + ".world", world.getName());
            for (int i = 0; i < COORDINATES.length; i++) {
                cfg().set(path + ".bounds." + COORDINATES[i], normalized[i]);
            }
            if (cfg().getConfigurationSection(path + ".mechanisms") == null) {
                cfg().createSection(path + ".mechanisms");
            }
            persist();
            return;
        }
        String coordinate = COORDINATES[index];
        plugin.menus().input().prompt(viewer, "gui.redstone-regions.coordinate." + coordinate, text -> {
            try {
                int value = Integer.parseInt(text.trim());
                if ((coordinate.endsWith("x") || coordinate.endsWith("z"))
                        && (value < -30_000_000 || value > 30_000_000)) {
                    throw new NumberFormatException();
                }
                values[index] = value;
                askBounds(id, world, values, index + 1);
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.invalid-number", Messenger.p("value", text));
                askBounds(id, world, values, index);
            }
        }, this::open);
    }

    private void confirmDelete(String id) {
        plugin.menus().input().prompt(viewer, "gui.redstone-regions.confirm-delete", text -> {
            if (!text.equalsIgnoreCase("DELETE")) {
                msg().send(viewer, "gui.input.cancelled");
                open();
                return;
            }
            cfg().set(ROOT + "." + id, null);
            persist();
        }, this::open);
    }

    private void persist() {
        try {
            plugin.configs().save(FILE);
            plugin.modules().reloadActive();
            msg().ok(viewer, "gui.redstone-regions.saved");
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(List.of(FILE)).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar " + FILE + " en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }

    @Override
    protected Supplier<dev.sourcecore.gui.Menu> parent() {
        return () -> new ToolsMenu(plugin, viewer);
    }
}

package dev.sourcecore.module.guide;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** Menú principal de la guía y vista de detalle de cada página. */
public final class GuideMenu extends Menu {

    private final String pageId;

    public GuideMenu(SourceCorePlugin plugin, Player viewer) {
        this(plugin, viewer, null);
    }

    private GuideMenu(SourceCorePlugin plugin, Player viewer, String pageId) {
        super(plugin, viewer, pageId == null ? 4 : 3);
        this.pageId = pageId;
    }

    @Override
    protected Component title() {
        return pageId == null
                ? msg().component(viewer, "guide.title")
                : msg().component(viewer, "guide.page." + pageId + ".name");
    }

    private ConfigurationSection pages() {
        return plugin.configs().get("menus.yml").getConfigurationSection("guide.pages");
    }

    private Material material(String name, Material fallback) {
        Material material = name == null ? null : Material.matchMaterial(name);
        return material == null || !material.isItem() ? fallback : material;
    }

    @Override
    protected void build() {
        fillEmpty();
        if (pageId == null) {
            buildIndex();
        } else {
            buildPage();
        }
    }

    private void buildIndex() {
        ConfigurationSection pages = pages();
        List<String> ids = pages == null ? new ArrayList<>() : new ArrayList<>(pages.getKeys(false));
        int auto = 10;
        for (String id : ids) {
            ConfigurationSection section = pages.getConfigurationSection(id);
            if (section == null) {
                continue;
            }
            int slot = section.getInt("slot", auto);
            auto = slot + 2;
            Material icon = material(section.getString("icon"), Material.BOOK);
            set(slot, styled("page-" + id, "page", ItemBuilder.of(icon)
                    .name(msg().item(viewer, "guide.page." + id + ".name"))
                    .lore(msg().itemLines(viewer, "guide.page." + id + ".summary"))
                    .lore(msg().item(viewer, "guide.open-hint"))), click -> new GuideMenu(plugin, viewer, id).open());
        }
        set(31, icon(Material.BARRIER, "gui.common.close"), click -> viewer.closeInventory());
    }

    private void buildPage() {
        ConfigurationSection section = pages() == null ? null : pages().getConfigurationSection(pageId);
        Material icon = material(section == null ? null : section.getString("icon"), Material.BOOK);
        set(13, styled("page-" + pageId, "page", ItemBuilder.of(icon)
                .name(msg().item(viewer, "guide.page." + pageId + ".name"))
                .lore(msg().itemLines(viewer, "guide.page." + pageId + ".lore"))
                .glow(true)));
        String command = section == null ? null : section.getString("command");
        if (command != null && !command.isBlank()) {
            set(15, icon(Material.COMMAND_BLOCK, "guide.run-command", dev.sourcecore.lang.Messenger.p("command", command)),
                    click -> {
                        viewer.closeInventory();
                        viewer.performCommand(command);
                    });
        }
        backButton(18, () -> new GuideMenu(plugin, viewer));
        closeButton(22);
    }
}

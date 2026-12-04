package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** Menú de seis filas con paginación, búsqueda opcional y navegación. */
public abstract class PagedMenu<T> extends Menu {

    private static final int CONTENT = 45;

    private int page;
    protected String query = "";

    protected PagedMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 6);
    }

    protected abstract List<T> entries();

    protected abstract ItemStack icon(T entry);

    protected abstract void onSelect(T entry, MenuItem.MenuClick click);

    /** Menú al que vuelve el botón "Volver"; null cierra el inventario. */
    protected abstract Supplier<Menu> parent();

    protected boolean searchable() {
        return false;
    }

    protected String searchText(T entry) {
        return "";
    }

    /** Botones adicionales en los slots 46, 47, 51 y 52. */
    protected void extraButtons() {
    }

    @Override
    protected final void build() {
        List<T> filtered = new ArrayList<>();
        String needle = query.toLowerCase(Locale.ROOT);
        for (T entry : entries()) {
            if (needle.isEmpty() || searchText(entry).toLowerCase(Locale.ROOT).contains(needle)) {
                filtered.add(entry);
            }
        }
        int pages = Math.max(1, (filtered.size() + CONTENT - 1) / CONTENT);
        page = Math.max(0, Math.min(page, pages - 1));
        int start = page * CONTENT;
        for (int i = 0; i < CONTENT && start + i < filtered.size(); i++) {
            T entry = filtered.get(start + i);
            set(i, icon(entry), click -> onSelect(entry, click));
        }
        for (int slot = CONTENT; slot < 54; slot++) {
            set(slot, filler());
        }
        Supplier<Menu> parent = parent();
        if (parent == null) {
            parent = () -> null;
        }
        backButton(45, parent);
        if (page > 0) {
            set(48, icon(Material.ARROW, "gui.common.prev"), click -> {
                page--;
                refresh();
            });
        }
        set(49, icon(Material.PAPER, "gui.common.page",
                Messenger.p("page", page + 1), Messenger.p("pages", pages), Messenger.p("total", filtered.size())));
        if (page < pages - 1) {
            set(50, icon(Material.ARROW, "gui.common.next"), click -> {
                page++;
                refresh();
            });
        }
        if (searchable()) {
            set(47, icon(Material.NAME_TAG, query.isEmpty() ? "gui.common.search" : "gui.common.search-active",
                    Messenger.p("query", query)), click -> {
                if (click.isRight() && !query.isEmpty()) {
                    query = "";
                    page = 0;
                    refresh();
                    return;
                }
                plugin.menus().input().prompt(viewer, "gui.common.search-prompt", text -> {
                    query = text;
                    page = 0;
                    open();
                }, this::open);
            });
        }
        extraButtons();
        closeButton(53);
    }
}

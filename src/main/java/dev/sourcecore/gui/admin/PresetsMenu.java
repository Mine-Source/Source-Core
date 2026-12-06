package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.Profiles;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.io.IOException;

/** Presets de perfil: aplican límites y protecciones razonables (con confirmación y copia de seguridad). */
public final class PresetsMenu extends Menu {

    private Profiles.Intensity intensity = Profiles.Intensity.BALANCED;

    public PresetsMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.presets.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        int slot = 10;
        String active = plugin.configs().get("performance.yml").getString("profile", "general-purpose");
        for (Profiles.Profile profile : Profiles.ALL) {
            String id = "profile-" + profile.id();
            String key = langKey(id, "profile", "gui.profiles." + profile.id(), ".name", ".desc");
            set(slot++, styled(id, "profile", ItemBuilder.of(profile.icon()).glow(profile.id().equals(active))
                    .name(msg().item(viewer, key + ".name"))
                    .lore(msg().itemLines(viewer, key + ".desc"))
                    .lore(msg().item(viewer, "gui.presets.apply-hint"))), click -> confirm(profile));
        }
        set(22, icon(Material.COMPARATOR, "gui.presets.intensity", Messenger.c("value",
                msg().component(viewer, "gui.presets.intensity-" + intensity.name().toLowerCase()))), click -> {
            Profiles.Intensity[] values = Profiles.Intensity.values();
            intensity = values[(intensity.ordinal() + 1) % values.length];
            refresh();
        });
        backButton(27, () -> new SettingsCategoryMenu(plugin, viewer));
        closeButton(31);
    }

    private void confirm(Profiles.Profile profile) {
        new ConfirmMenu(plugin, viewer, "gui.presets.confirm", () -> {
            try {
                Profiles.applyPreset(plugin, profile, intensity);
                for (String file : new String[]{"limits.yml", "config.yml", "performance.yml"}) {
                    plugin.configs().save(file);
                }
                plugin.modules().reloadActive();
                msg().ok(viewer, "gui.presets.applied", Messenger.p("profile", profile.id()));
            } catch (IOException ex) {
                msg().error(viewer, "errors.save-failed", Messenger.p("file", "limits.yml"));
            }
        }, () -> new PresetsMenu(plugin, viewer).open(), Messenger.p("profile", profile.id())).open();
    }
}

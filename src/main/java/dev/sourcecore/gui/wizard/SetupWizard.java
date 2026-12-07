package dev.sourcecore.gui.wizard;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.Profiles;
import dev.sourcecore.config.Settings;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.admin.DashboardMenu;
import dev.sourcecore.gui.admin.Ui;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Asistente de primera configuración en siete pasos: idioma, tipo de servidor, módulos, perfil de
 * rendimiento, protecciones, personalización y resumen. No se escribe nada hasta confirmar el resumen.
 */
public final class SetupWizard extends Menu {

    private static final int STEPS = 7;
    private static final int[] PEARL_OPTIONS = {0, 5, 10, 15};

    private int step;
    private String language;
    private Profiles.Profile profile;
    private Profiles.Intensity intensity = Profiles.Intensity.BALANCED;
    private final Map<String, Boolean> modules = new LinkedHashMap<>();
    private boolean rateLimits;
    private boolean oversized;
    private boolean alertsEnabled;
    private boolean notifyStaff;
    private int pearlCooldown;
    private boolean sounds;
    private boolean actionbar;
    private boolean guideOnJoin;
    private boolean overrideBuiltin;

    public SetupWizard(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
        var config = plugin.configs().get("config.yml");
        this.language = plugin.localization().defaultLanguage();
        this.profile = Profiles.get(plugin.configs().get("performance.yml").getString("profile", "general-purpose"));
        for (Module module : plugin.modules().all()) {
            modules.put(module.id(), plugin.modules().isActive(module.id()));
        }
        this.rateLimits = config.getBoolean("protection.rate-limits.enabled", true);
        this.oversized = config.getBoolean("protection.items.detect-oversized", true);
        this.notifyStaff = config.getBoolean("protection.notify-staff", true);
        this.alertsEnabled = plugin.configs().get("performance.yml").getBoolean("alerts.enabled", true);
        this.pearlCooldown = config.getInt("protection.ender-pearls.cooldown-seconds", 0);
        this.sounds = config.getBoolean("messages.sounds", true);
        this.actionbar = config.getBoolean("messages.actionbar", true);
        this.guideOnJoin = plugin.configs().get("menus.yml").getBoolean("guide.show-on-first-join", true);
        this.overrideBuiltin = config.getBoolean("commands.override-builtin", false);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.wizard.title", Messenger.p("step", step + 1), Messenger.p("steps", STEPS));
    }

    private String stepKey() {
        return "gui.wizard.step" + (step + 1);
    }

    @Override
    protected void build() {
        fillEmpty();
        set(4, icon(Material.NETHER_STAR, stepKey(), Messenger.p("step", step + 1), Messenger.p("steps", STEPS)));
        switch (step) {
            case 0 -> languageStep();
            case 1 -> profileStep();
            case 2 -> modulesStep();
            case 3 -> intensityStep();
            case 4 -> protectionStep();
            case 5 -> personalizationStep();
            default -> summaryStep();
        }
        if (step > 0) {
            set(27, icon(Material.ARROW, "gui.wizard.previous"), click -> {
                step--;
                refreshTitle();
            });
        } else {
            set(27, icon(Material.ARROW, "gui.common.back"), click -> new DashboardMenu(plugin, viewer).open());
        }
        set(31, icon(Material.BARRIER, "gui.wizard.cancel"), click -> viewer.closeInventory());
        if (step < STEPS - 1) {
            set(35, icon(Material.LIME_DYE, "gui.wizard.next"), click -> {
                step++;
                refreshTitle();
            });
        } else {
            set(35, iconGlow(Material.EMERALD, true, "gui.wizard.finish"), click -> new ConfirmMenu(plugin, viewer, "gui.wizard.confirm",
                    this::apply, () -> this.open()).open());
        }
    }

    // ---- Pasos ----

    private void languageStep() {
        int slot = 10;
        for (String code : plugin.localization().available()) {
            if (slot > 16) {
                break;
            }
            String chosen = code;
            set(slot++, styled("language-" + code, "language", ItemBuilder.of(Material.BOOK).glow(code.equals(language)).name(Component.text(code)
                    .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false))
                    .lore(msg().item(viewer, code.equals(language) ? "gui.wizard.selected" : "gui.wizard.select"))), click -> {
                language = chosen;
                refresh();
            });
        }
    }

    private void profileStep() {
        int slot = 10;
        for (Profiles.Profile candidate : Profiles.ALL) {
            String elementId = "profile-" + candidate.id();
            String key = langKey(elementId, "profile", "gui.profiles." + candidate.id(), ".name", ".desc");
            set(slot++, styled(elementId, "profile", ItemBuilder.of(candidate.icon()).glow(candidate.id().equals(profile.id()))
                    .name(msg().item(viewer, key + ".name"))
                    .lore(msg().itemLines(viewer, key + ".desc"))
                    .lore(msg().item(viewer, candidate.id().equals(profile.id()) ? "gui.wizard.selected" : "gui.wizard.select"))), click -> {
                profile = candidate;
                for (String id : modules.keySet()) {
                    modules.put(id, Profiles.moduleEnabled(candidate, id));
                }
                pearlCooldown = candidate.pearlCooldown();
                refresh();
            });
        }
    }

    private void modulesStep() {
        int[] slots = {9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26};
        int index = 0;
        for (Map.Entry<String, Boolean> entry : modules.entrySet()) {
            if (index >= slots.length) {
                break;
            }
            String id = entry.getKey();
            boolean on = entry.getValue();
            String elementId = "module-" + id;
            String key = langKey(elementId, "module", "gui.modules." + id, ".name", ".desc");
            set(slots[index++], styled(elementId, "module", ItemBuilder.of(Ui.moduleIcon(id)).glow(on)
                    .name(msg().item(viewer, key + ".name"))
                    .lore(msg().itemLines(viewer, key + ".desc"))
                    .lore(msg().item(viewer, on ? "gui.common.on" : "gui.common.off"))), click -> {
                modules.put(id, !on);
                refresh();
            });
        }
    }

    private void intensityStep() {
        int slot = 11;
        for (Profiles.Intensity candidate : Profiles.Intensity.values()) {
            String elementId = "intensity-" + candidate.name().toLowerCase();
            String key = langKey(elementId, "intensity", "gui.wizard.intensity." + candidate.name().toLowerCase(), ".name", ".lore");
            boolean current = candidate == intensity;
            set(slot, styled(elementId, "intensity", ItemBuilder.of(switch (candidate) {
                case STRICT -> Material.IRON_BLOCK;
                case BALANCED -> Material.GOLD_BLOCK;
                case PERMISSIVE -> Material.DIAMOND_BLOCK;
            }).glow(current).name(msg().item(viewer, key + ".name")).lore(msg().itemLines(viewer, key + ".lore"))
                    .lore(msg().item(viewer, current ? "gui.wizard.selected" : "gui.wizard.select"))), click -> {
                intensity = candidate;
                refresh();
            });
            slot += 2;
        }
        var perf = plugin.configs().get("performance.yml");
        set(22, icon(Material.COMPARATOR, "gui.wizard.distances",
                Messenger.p("view", perf.getInt("optimization.profiles." + profile.id() + ".view-distance", 8)),
                Messenger.p("simulation", perf.getInt("optimization.profiles." + profile.id() + ".simulation-distance", 6))));
    }

    private void toggle(int slot, Material material, String key, boolean value, Runnable flip) {
        set(slot, iconGlow(material, value, key, Messenger.c("state", msg().component(viewer, value ? "gui.common.on" : "gui.common.off"))),
                click -> {
                    flip.run();
                    refresh();
                });
    }

    private void protectionStep() {
        toggle(10, Material.SHIELD, "gui.wizard.rate-limits", rateLimits, () -> rateLimits = !rateLimits);
        toggle(11, Material.ANVIL, "gui.wizard.oversized", oversized, () -> oversized = !oversized);
        toggle(12, Material.BELL, "gui.wizard.alerts", alertsEnabled, () -> alertsEnabled = !alertsEnabled);
        toggle(13, Material.PAPER, "gui.wizard.notify-staff", notifyStaff, () -> notifyStaff = !notifyStaff);
        set(14, icon(Material.ENDER_PEARL, "gui.wizard.pearl", Messenger.p("seconds", pearlCooldown)), click -> {
            int next = PEARL_OPTIONS[0];
            for (int i = 0; i < PEARL_OPTIONS.length; i++) {
                if (PEARL_OPTIONS[i] == pearlCooldown) {
                    next = PEARL_OPTIONS[(i + 1) % PEARL_OPTIONS.length];
                    break;
                }
            }
            pearlCooldown = next;
            refresh();
        });
    }

    private void personalizationStep() {
        toggle(10, Material.NOTE_BLOCK, "gui.wizard.sounds", sounds, () -> sounds = !sounds);
        toggle(11, Material.NAME_TAG, "gui.wizard.actionbar", actionbar, () -> actionbar = !actionbar);
        toggle(12, Material.WRITTEN_BOOK, "gui.wizard.guide-on-join", guideOnJoin, () -> guideOnJoin = !guideOnJoin);
        toggle(13, Material.COMMAND_BLOCK, "gui.wizard.override", overrideBuiltin, () -> overrideBuiltin = !overrideBuiltin);
    }

    private void summaryStep() {
        List<String> enabled = new ArrayList<>();
        for (Map.Entry<String, Boolean> entry : modules.entrySet()) {
            if (entry.getValue()) {
                enabled.add(entry.getKey());
            }
        }
        set(11, icon(Material.BOOK, "gui.wizard.summary.language", Messenger.p("language", language)));
        set(12, icon(profile.icon(), "gui.wizard.summary.profile", Messenger.p("profile", profile.id()),
                Messenger.p("intensity", intensity.name().toLowerCase())));
        set(13, icon(Material.COMPARATOR, "gui.wizard.summary.modules", Messenger.p("enabled", enabled.size()),
                Messenger.p("total", modules.size()), Messenger.p("list", String.join(", ", enabled))));
        set(14, icon(Material.SHIELD, "gui.wizard.summary.protection", Messenger.p("rate", rateLimits),
                Messenger.p("oversized", oversized), Messenger.p("pearl", pearlCooldown)));
        set(15, icon(Material.NAME_TAG, "gui.wizard.summary.personalization", Messenger.p("sounds", sounds),
                Messenger.p("actionbar", actionbar), Messenger.p("guide", guideOnJoin)));
    }

    // ---- Aplicación ----

    private void apply() {
        try {
            var config = plugin.configs().get("config.yml");
            Profiles.applyPreset(plugin, profile, intensity);
            for (Map.Entry<String, Boolean> entry : modules.entrySet()) {
                plugin.configs().get("modules.yml").set("modules." + entry.getKey(), entry.getValue());
            }
            config.set("language.default", language);
            List<String> enabled = new ArrayList<>(config.getStringList("language.enabled"));
            if (!enabled.contains(language)) {
                enabled.add(language);
            }
            config.set("language.enabled", enabled);
            config.set("protection.rate-limits.enabled", rateLimits);
            config.set("protection.items.detect-oversized", oversized);
            config.set("protection.notify-staff", notifyStaff);
            config.set("protection.ender-pearls.cooldown-seconds", pearlCooldown);
            plugin.configs().get("performance.yml").set("alerts.enabled", alertsEnabled);
            config.set("messages.sounds", sounds);
            config.set("messages.actionbar", actionbar);
            config.set("commands.override-builtin", overrideBuiltin);
            plugin.configs().get("menus.yml").set("guide.show-on-first-join", guideOnJoin);
            config.set("setup-complete", true);
            Set<String> files = new LinkedHashSet<>(List.of("config.yml", "modules.yml", "menus.yml", "performance.yml", "limits.yml"));
            Set<String> correctedFiles = new LinkedHashSet<>();
            Settings.validateAll(plugin.configs(), plugin.getLogger(), correctedFiles);
            files.addAll(correctedFiles);
            plugin.configs().saveAll(files);
            plugin.localization().setDefaultLanguage(language);
            plugin.modules().reconcile();
            plugin.modules().reloadActive();
            msg().ok(viewer, "gui.wizard.done");
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(files).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar la configuración en memoria después de aplicar el asistente.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", "config.yml"));
        }
    }
}

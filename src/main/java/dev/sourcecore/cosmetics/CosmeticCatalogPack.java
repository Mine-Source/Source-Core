package dev.sourcecore.cosmetics;

import org.bukkit.Material;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Versioned SourceCosmetics starter catalog, materialized as stable SourceCore item IDs. */
final class CosmeticCatalogPack {
    private static final String[] MOTIFS = {
            "Aurora", "Nebulosa", "Eclipse", "Cometa", "Supernova", "Prisma", "Cristal", "Tempestad",
            "Abismo", "Fenix", "Dragon", "Kraken", "Loto", "Sakura", "Cobalto", "Onix", "Rubi",
            "Zafiro", "Esmeralda", "Amatista", "Solar", "Lunar", "Arcano", "Astral", "Quantum",
            "Cyber", "Glitch", "Voltaje", "Cosmos", "Infinito"
    };
    private static final String[] COLOR_FORMS = {
            "Prisma", "Neon", "Aurora", "Opalo", "Iris", "Espectral", "Cosmico", "Fluor",
            "Satin", "Galactico"
    };
    private static final String[][] PALETTES = {
            {"#ff006e", "#8338ec"}, {"#3a86ff", "#00f5d4"}, {"#ffbe0b", "#fb5607"},
            {"#80ffdb", "#5390d9"}, {"#c77dff", "#ffafcc"}, {"#06d6a0", "#118ab2"},
            {"#f72585", "#7209b7"}, {"#4cc9f0", "#4361ee"}, {"#fca311", "#e63946"},
            {"#b8f2e6", "#5e60ce"}, {"#ff595e", "#ffca3a"}, {"#8ac926", "#1982c4"},
            {"#6a4c93", "#1982c4"}, {"#ff70a6", "#ff9770"}, {"#00bbf9", "#9b5de5"},
            {"#d00000", "#ffba08"}, {"#2dc653", "#007f5f"}, {"#48cae4", "#03045e"},
            {"#e0aaff", "#7b2cbf"}, {"#f8f9fa", "#adb5bd"}, {"#39ff14", "#00f5ff"},
            {"#ff4d6d", "#c9184a"}, {"#fee440", "#f15bb5"}, {"#80ed99", "#57cc99"},
            {"#7400b8", "#4ea8de"}
    };
    private static final String[] JOIN_LINES = {
            "✦ <player> ha cruzado el portal", "☄ El universo celebra la llegada de <player>",
            "⚡ <player> entra con energia renovada", "♛ Un nuevo capitulo comienza con <player>",
            "❄ <player> llega desde tierras lejanas", "✧ Las estrellas anuncian a <player>",
            "♬ La aventura recibe a <player>", "☀ Un nuevo amanecer para <player>",
            "◆ <player> se une a nuestra historia", "☘ La naturaleza da la bienvenida a <player>",
            "⚔ <player> se prepara para la batalla", "☾ La noche trae consigo a <player>",
            "✺ <player> ilumina este rincon del mundo", "➶ <player> acaba de aparecer en escena",
            "♢ Una nueva energia acompana a <player>", "✹ <player> ha llegado para dejar huella",
            "❖ El destino ha traido a <player>", "⟡ <player> se incorpora a la expedicion",
            "☁ Una brisa anuncia la llegada de <player>", "✪ Todos los caminos conducen a <player>"
    };
    private static final String[] QUIT_LINES = {
            "☾ <player> se pierde en el horizonte", "✦ <player> cierra este capitulo por ahora",
            "❄ <player> deja una estela de escarcha", "♬ La musica se detiene por ahora para <player>",
            "☄ <player> vuelve a cruzar el portal", "⚡ La energia de <player> se desvanece",
            "♢ <player> parte hacia una nueva aventura", "☁ El viento acompana la salida de <player>",
            "✧ Una estrella se aleja: <player>", "⚓ <player> zarpa hacia nuevos mares",
            "☘ El bosque despide a <player>", "◆ <player> se retira de la expedicion",
            "➶ <player> ha dejado la partida", "✺ El eco de <player> queda en el mundo",
            "♜ <player> se desconecta hasta la proxima"
    };
    private static final String[] SUBTITLES = {
            "La aventura apenas comienza", "Que tu viaje sea legendario", "El mundo te estaba esperando",
            "Tu historia continua aqui", "Brilla con luz propia", "Forja tu propio destino",
            "Nuevos horizontes te esperan", "La leyenda lleva tu nombre", "Cada paso crea una historia",
            "El siguiente nivel te espera", "Hoy puede ser extraordinario", "Haz que cada momento cuente",
            "Tu reino, tus reglas", "El viaje es tan importante como la meta", "Bienvenido a casa"
    };
    private record Effect(String id, String display, long price, String value, Material icon) { }

    private CosmeticCatalogPack() { }

    static Map<CosmeticService.Type, Map<String, CosmeticService.Item>> defaults() {
        Map<CosmeticService.Type, Map<String, CosmeticService.Item>> result = new EnumMap<>(CosmeticService.Type.class);
        for (CosmeticService.Type type : CosmeticService.Type.values()) result.put(type, new HashMap<>());
        addTags(result.get(CosmeticService.Type.TAG));
        addColors(result.get(CosmeticService.Type.NAMECOLOR), CosmeticService.Type.NAMECOLOR);
        addColors(result.get(CosmeticService.Type.CHATCOLOR), CosmeticService.Type.CHATCOLOR);
        addMessages(result.get(CosmeticService.Type.JOINMSG), true);
        addMessages(result.get(CosmeticService.Type.QUITMSG), false);
        addTitles(result.get(CosmeticService.Type.JOINTITLE));
        addEffects(result.get(CosmeticService.Type.PARTICLE), List.of(
                new Effect("aurora", "Aurora Boreal · Órbita", 4200, "anim:aurora", Material.FIREWORK_ROCKET),
                new Effect("orbit", "Satélites Arcanos", 3600, "anim:orbit", Material.ENDER_EYE),
                new Effect("spiral", "Espiral de Almas", 4800, "anim:spiral", Material.AMETHYST_SHARD),
                new Effect("halo", "Halo Celestial", 5200, "anim:halo", Material.NETHER_STAR),
                new Effect("wings", "Alas de Luz", 5600, "anim:wings", Material.FEATHER),
                new Effect("runes", "Runas Antiguas", 4600, "anim:runes", Material.ENCHANTED_BOOK),
                new Effect("inferno", "Fuego Eterno", 3900, "anim:inferno", Material.BLAZE_POWDER),
                new Effect("frost", "Jardín Glacial", 3800, "anim:frost", Material.PACKED_ICE),
                new Effect("galaxy", "Galaxia Viviente", 5900, "anim:galaxy", Material.END_CRYSTAL),
                new Effect("hearts", "Corazón Pulsante", 3500, "anim:hearts", Material.POPPY),
                new Effect("volt", "Tormenta Volt", 4300, "anim:volt", Material.LIGHTNING_ROD),
                new Effect("totem", "Bendición del Tótem", 5000, "anim:totem", Material.TOTEM_OF_UNDYING)
        ));
        addEffects(result.get(CosmeticService.Type.ARROWTRAIL), List.of(
                new Effect("aurora", "Flecha Aurora", 2600, "anim:aurora", Material.FIREWORK_ROCKET),
                new Effect("galaxy", "Flecha Galáctica", 3900, "anim:galaxy", Material.END_CRYSTAL),
                new Effect("inferno", "Flecha Infernal", 3200, "anim:inferno", Material.BLAZE_POWDER),
                new Effect("runes", "Flecha Rúnica", 3600, "anim:runes", Material.ENCHANTED_BOOK),
                new Effect("volt", "Flecha Eléctrica", 3400, "anim:volt", Material.LIGHTNING_ROD),
                new Effect("halo", "Flecha Celestial", 4800, "anim:halo", Material.NETHER_STAR)
        ));
        Map<CosmeticService.Type, Map<String, CosmeticService.Item>> immutable = new EnumMap<>(CosmeticService.Type.class);
        result.forEach((type, items) -> immutable.put(type, Map.copyOf(items)));
        return Map.copyOf(immutable);
    }

    private static void addTags(Map<String, CosmeticService.Item> target) {
        for (int i = 1; i <= 300; i++) {
            String id = String.format("pack_tag_%03d", i);
            String display = String.format("#%03d", i);
            put(target, CosmeticService.Type.TAG, id, display, wrap(colorFor(i), display, true),
                    "", 450, Material.NAME_TAG);
        }
    }

    private static void addColors(Map<String, CosmeticService.Item> target, CosmeticService.Type type) {
        for (int i = 0; i < PALETTES.length; i++) {
            for (int v = 0; v < COLOR_FORMS.length; v++) {
                String id = String.format("pack_%s_%03d", type.name().toLowerCase(), i * COLOR_FORMS.length + v + 1);
                String display = MOTIFS[i] + " · " + COLOR_FORMS[v] + " " + String.format("%02d", v + 1);
                String colors = PALETTES[i][0] + " > " + PALETTES[(i + v + 1) % PALETTES.length][1];
                long price = 300L + ((i * 37L + v * 53L) % 900L);
                put(target, type, id, display, colors, "", price,
                        type == CosmeticService.Type.NAMECOLOR ? Material.NAME_TAG : Material.PAPER);
            }
        }
    }

    private static void addMessages(Map<String, CosmeticService.Item> target, boolean join) {
        String[] lines = join ? JOIN_LINES : QUIT_LINES;
        CosmeticService.Type type = join ? CosmeticService.Type.JOINMSG : CosmeticService.Type.QUITMSG;
        for (int i = 0; i < lines.length; i++) {
            for (int v = 0; v < 4; v++) {
                String id = String.format("pack_%s_%03d", join ? "joinmsg" : "quitmsg", i * 4 + v + 1);
                String display = (join ? "Entrada " : "Despedida ")
                        + MOTIFS[(i + v * (join ? 3 : 5) + (join ? 0 : 7)) % MOTIFS.length] + " " + (v + 1);
                String style = colorFor(i + v + (join ? 0 : 9));
                long price = (join ? 350L : 250L) + v * 100L;
                put(target, type, id, display, wrap(style, lines[i], false), "", price, Material.OAK_SIGN);
            }
        }
    }

    private static void addTitles(Map<String, CosmeticService.Item> target) {
        String[] forms = {"ASCENDENTE", "ETERNO", "CELESTIAL", "SUPREMO"};
        for (int i = 0; i < SUBTITLES.length; i++) {
            for (int v = 0; v < 4; v++) {
                String id = String.format("pack_jointitle_%03d", i * 4 + v + 1);
                String title = "✦ " + MOTIFS[(i + v * 2 + 11) % MOTIFS.length].toUpperCase() + " " + forms[v];
                String subtitle = SUBTITLES[(i + v) % SUBTITLES.length] + " · <player>";
                String style = colorFor(i + v + 17);
                long price = 450L + v * 150L;
                put(target, CosmeticService.Type.JOINTITLE, id, title,
                        wrap(style, title, true), wrap(style, subtitle, false), price, Material.NAME_TAG);
            }
        }
    }

    private static void addEffects(Map<String, CosmeticService.Item> target, List<Effect> effects) {
        for (Effect effect : effects) put(target, target == null ? CosmeticService.Type.PARTICLE
                        : inferType(target), "pack_" + inferType(target).name().toLowerCase() + "_" + effect.id(),
                effect.display(), effect.value(), "", effect.price(), effect.icon());
    }

    private static CosmeticService.Type inferType(Map<String, CosmeticService.Item> target) {
        // The caller passes one of the two effect maps; the stable animation IDs are unique by category.
        return target == null ? CosmeticService.Type.PARTICLE : target == null
                ? CosmeticService.Type.PARTICLE : null;
    }

    private static void put(Map<String, CosmeticService.Item> target, CosmeticService.Type type, String id,
                            String display, String value, String subtitle, long price, Material icon) {
        target.put(id, new CosmeticService.Item(type, id, display, value, subtitle,
                BigDecimal.valueOf(price), icon, "", true));
    }

    private static String colorFor(int seed) {
        int first = Math.floorMod(seed, PALETTES.length);
        int second = Math.floorMod(seed / PALETTES.length + first + 1, PALETTES.length);
        return PALETTES[first][0] + " > " + PALETTES[second][1];
    }

    private static String wrap(String colors, String text, boolean bold) {
        List<String> hexes = new ArrayList<>();
        for (String part : colors.split("\\s*>\\s*")) {
            String value = part.trim().toLowerCase();
            if (value.matches("#[0-9a-f]{6}")) hexes.add(value);
        }
        String open;
        String close;
        if (hexes.size() >= 2) {
            open = "<gradient:" + String.join(":", hexes) + ">";
            close = "</gradient>";
        } else if (hexes.size() == 1) {
            open = "<" + hexes.get(0) + ">";
            close = "</" + hexes.get(0) + ">";
        } else {
            open = "";
            close = "";
        }
        return open + (bold ? "<bold>" : "") + text + (bold ? "</bold>" : "") + close;
    }
}

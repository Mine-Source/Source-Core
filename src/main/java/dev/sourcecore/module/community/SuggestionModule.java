package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Community suggestions with deduplication, bounded submissions, votes and staff triage. */
public final class SuggestionModule implements Module {
    private static final long COOLDOWN_MILLIS = 120_000L;
    private static final int MAX_TEXT = 1000;
    private final SourceCorePlugin plugin;
    private final ConcurrentHashMap<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    public SuggestionModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "suggestions"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new SuggestCommand(), new SuggestionsCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        cooldowns.clear();
    }

    private final class SuggestCommand extends SimpleCommand {
        private SuggestCommand() { super(plugin, "suggest", "sourcecore.suggest"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden enviar sugerencias.", NamedTextColor.RED));
                return;
            }
            if (args.length < 2) {
                sender.sendMessage(Component.text("Uso: /suggest <categoría> <idea>", NamedTextColor.YELLOW));
                return;
            }
            String category = args[0].toLowerCase(Locale.ROOT);
            if (!category.matches("[a-z0-9_-]{2,24}")) {
                sender.sendMessage(Component.text("Categoría inválida (2-24 letras, números, _ o -).", NamedTextColor.RED));
                return;
            }
            String idea = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim();
            if (idea.length() < 10 || idea.length() > MAX_TEXT) {
                sender.sendMessage(Component.text("La sugerencia debe tener entre 10 y " + MAX_TEXT + " caracteres.", NamedTextColor.RED));
                return;
            }
            long now = System.currentTimeMillis();
            cooldowns.entrySet().removeIf(entry -> now - entry.getValue() >= COOLDOWN_MILLIS);
            Long previous = cooldowns.get(player.getUniqueId());
            if (previous != null && now - previous < COOLDOWN_MILLIS) {
                long remaining = Math.max(1, (COOLDOWN_MILLIS - (now - previous) + 999) / 1000);
                player.sendMessage(Component.text("Espera " + remaining + " s antes de enviar otra sugerencia.", NamedTextColor.RED));
                return;
            }
            cooldowns.put(player.getUniqueId(), now);
            UUID authorId = player.getUniqueId();
            String authorName = player.getName();
            String normalized = idea.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
            plugin.database().transaction(connection -> {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_suggestions WHERE author_uuid=? AND status IN ('OPEN','PLANNED')")) {
                    count.setString(1, authorId.toString());
                    try (ResultSet rows = count.executeQuery()) {
                        if (rows.next() && rows.getInt(1) >= 5) return -1L;
                    }
                }
                try (PreparedStatement duplicate = connection.prepareStatement(
                        "SELECT id FROM sourcecore_suggestions WHERE author_uuid=? AND text_norm=? "
                                + "AND status IN ('OPEN','PLANNED','IMPLEMENTED') LIMIT 1")) {
                    duplicate.setString(1, authorId.toString());
                    duplicate.setString(2, normalized);
                    try (ResultSet rows = duplicate.executeQuery()) {
                        if (rows.next()) return -2L;
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_suggestions(author_uuid,author_name,category,text,text_norm,status,created_at,updated_at) "
                                + "VALUES(?,?,?,?,?,'OPEN',?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, authorId.toString());
                    insert.setString(2, authorName);
                    insert.setString(3, category);
                    insert.setString(4, idea);
                    insert.setString(5, normalized);
                    insert.setLong(6, now);
                    insert.setLong(7, now);
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new java.sql.SQLException("Suggestion insert did not return an ID");
                        return keys.getLong(1);
                    }
                }
            }).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    cooldowns.remove(player.getUniqueId(), now);
                    if (player.isOnline()) player.sendMessage(Component.text("No se pudo guardar tu sugerencia.", NamedTextColor.RED));
                    plugin.getLogger().warning("Suggestion submission failed: " + failure.getClass().getSimpleName());
                } else if (id == null || id < 0) {
                    cooldowns.remove(player.getUniqueId(), now);
                    if (player.isOnline()) player.sendMessage(Component.text(
                            id != null && id == -1 ? "Ya tienes cinco sugerencias abiertas o planificadas." : "Ya enviaste una sugerencia igual.",
                            NamedTextColor.RED));
                } else {
                    if (player.isOnline()) player.sendMessage(Component.text("Sugerencia #" + id + " enviada. ¡Gracias!", NamedTextColor.GREEN));
                    for (Player staff : Bukkit.getOnlinePlayers()) {
                        if (staff.hasPermission("sourcecore.suggestions.manage")) {
                            staff.sendMessage(Component.text("[Sugerencia #" + id + "] " + player.getName()
                                    + " (" + category + "): " + idea, NamedTextColor.GOLD));
                        }
                    }
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "suggestion.create", Long.toString(id), "SUCCESS", "category=" + category);
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("general", "gameplay", "economy", "events", "website")
                    .stream().filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class SuggestionsCommand extends SimpleCommand {
        private SuggestionsCommand() { super(plugin, "suggestions", "sourcecore.suggest"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 0 && args[0].equalsIgnoreCase("vote")) {
                vote(sender, args);
            } else if (args.length > 0 && args[0].equalsIgnoreCase("status")) {
                status(sender, args);
            } else {
                list(sender, args);
            }
        }

        private void vote(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden votar.", NamedTextColor.RED));
                return;
            }
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /suggestions vote <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(sender, args[1]);
            if (id <= 0) return;
            UUID voterId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT status FROM sourcecore_suggestions WHERE id=?")) {
                    exists.setLong(1, id);
                    try (ResultSet rows = exists.executeQuery()) {
                        if (!rows.next()) return -1;
                        if (rows.getString(1).equals("DECLINED")) return -2;
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_suggestion_votes(suggestion_id,voter_uuid,created_at) VALUES(?,?,?)")) {
                    insert.setLong(1, id);
                    insert.setString(2, voterId.toString());
                    insert.setLong(3, System.currentTimeMillis());
                    return insert.executeUpdate();
                }
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo registrar tu voto.", NamedTextColor.RED));
                else if (result == null || result == -1) player.sendMessage(Component.text("Sugerencia no encontrada.", NamedTextColor.RED));
                else if (result == -2) player.sendMessage(Component.text("No puedes votar una sugerencia rechazada.", NamedTextColor.RED));
                else player.sendMessage(Component.text(result == 0 ? "Ya habías votado por esa sugerencia." : "¡Voto registrado!", NamedTextColor.GREEN));
            }));
        }

        private void status(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.suggestions.manage")) {
                sender.sendMessage(Component.text("No tienes permiso para gestionar sugerencias.", NamedTextColor.RED));
                return;
            }
            if (args.length < 3) {
                sender.sendMessage(Component.text("Uso: /suggestions status <id> <OPEN|PLANNED|IMPLEMENTED|DECLINED> [respuesta]", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(sender, args[1]);
            if (id <= 0) return;
            String status = args[2].toUpperCase(Locale.ROOT);
            if (!List.of("OPEN", "PLANNED", "IMPLEMENTED", "DECLINED").contains(status)) {
                sender.sendMessage(Component.text("Estado inválido.", NamedTextColor.RED));
                return;
            }
            String response = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)).trim() : "";
            if (response.length() > 500) {
                sender.sendMessage(Component.text("La respuesta no puede superar 500 caracteres.", NamedTextColor.RED));
                return;
            }
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_suggestions SET status=?,response=?,updated_at=? WHERE id=?")) {
                    update.setString(1, status);
                    update.setString(2, response.isBlank() ? null : response);
                    update.setLong(3, System.currentTimeMillis());
                    update.setLong(4, id);
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo actualizar la sugerencia.", NamedTextColor.RED));
                else if (updated == 0) sender.sendMessage(Component.text("Sugerencia no encontrada.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Sugerencia #" + id + " actualizada: " + status, NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "suggestion.status", Long.toString(id), "SUCCESS", status + " " + response);
                }
            }));
        }

        private void list(CommandSender sender, String[] args) {
            int limit = 20;
            if (args.length > 0) {
                try { limit = Math.max(1, Math.min(50, Integer.parseInt(args[0]))); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Uso: /suggestions [cantidad] | vote <id> | status <id> <estado> [respuesta]", NamedTextColor.YELLOW));
                    return;
                }
            }
            final int requested = limit;
            plugin.database().supply(connection -> {
                List<String> entries = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT s.id,s.author_name,s.category,s.status,s.text,COUNT(v.voter_uuid) "
                                + "FROM sourcecore_suggestions s LEFT JOIN sourcecore_suggestion_votes v ON v.suggestion_id=s.id "
                                + "GROUP BY s.id ORDER BY COUNT(v.voter_uuid) DESC,s.created_at DESC LIMIT ?")) {
                    query.setInt(1, requested);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) {
                            String body = rows.getString(5);
                            if (body.length() > 180) body = body.substring(0, 180) + "…";
                            entries.add("#" + rows.getLong(1) + " " + rows.getString(2) + " ["
                                    + rows.getString(3) + "/" + rows.getString(4) + ", votos=" + rows.getInt(6) + "] " + body);
                        }
                    }
                }
                return List.copyOf(entries);
            }).whenComplete((entries, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudieron cargar las sugerencias.", NamedTextColor.RED));
                else if (entries.isEmpty()) sender.sendMessage(Component.text("Todavía no hay sugerencias.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Sugerencias de la comunidad:", NamedTextColor.GOLD));
                    entries.forEach(entry -> sender.sendMessage(Component.text(entry, NamedTextColor.YELLOW)));
                    sender.sendMessage(Component.text("Vota con /suggestions vote <id>.", NamedTextColor.GRAY));
                }
            }));
        }

        private long parseId(CommandSender sender, String raw) {
            try {
                long id = Long.parseLong(raw);
                if (id > 0) return id;
            } catch (NumberFormatException ignored) { }
            sender.sendMessage(Component.text("ID de sugerencia inválido.", NamedTextColor.RED));
            return -1;
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("vote", "status", "10", "20", "50").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 3 && args[0].equalsIgnoreCase("status")
                    && sender.hasPermission("sourcecore.suggestions.manage")) {
                return List.of("OPEN", "PLANNED", "IMPLEMENTED", "DECLINED").stream()
                        .filter(value -> value.startsWith(args[2].toUpperCase(Locale.ROOT))).toList();
            }
            return List.of();
        }
    }
}

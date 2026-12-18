package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.storage.PlayerData;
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
import java.util.concurrent.CompletableFuture;

/** Private staff notes attached to player UUIDs, independent of mutable player names. */
public final class PlayerNotesModule implements Module {
    private static final int MAX_NOTE_LENGTH = 1000;
    private final SourceCorePlugin plugin;

    public PlayerNotesModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "player-notes"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new NoteCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
    }

    private CompletableFuture<PlayerData> resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return CompletableFuture.completedFuture(new PlayerData(online.getUniqueId(), online.getName()));
        return plugin.players().repository().findByName(name).thenApply(optional -> optional.orElse(null));
    }

    private final class NoteCommand extends SimpleCommand {
        private NoteCommand() { super(plugin, "note", "sourcecore.admin.notes"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "add" -> add(sender, args);
                case "list" -> list(sender, args);
                case "delete", "remove" -> delete(sender, args);
                default -> usage(sender);
            }
        }

        private void add(CommandSender sender, String[] args) {
            if (args.length < 3) {
                sender.sendMessage(Component.text("Uso: /note add <jugador> <nota>", NamedTextColor.YELLOW));
                return;
            }
            String targetName = args[1];
            String note = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
            if (note.isBlank() || note.length() > MAX_NOTE_LENGTH) {
                sender.sendMessage(Component.text("La nota debe tener entre 1 y " + MAX_NOTE_LENGTH + " caracteres.", NamedTextColor.RED));
                return;
            }
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            resolve(targetName).thenCompose(target -> {
                if (target == null) return CompletableFuture.completedFuture(-1L);
                UUID targetId = target.uuid();
                String safeTargetName = target.name();
                return plugin.database().transaction(connection -> {
                    try (PreparedStatement count = connection.prepareStatement(
                            "SELECT COUNT(*) FROM sourcecore_player_notes WHERE target_uuid=?")) {
                        count.setString(1, targetId.toString());
                        try (ResultSet rows = count.executeQuery()) {
                            if (rows.next() && rows.getInt(1) >= 500) return -2L;
                        }
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO sourcecore_player_notes(target_uuid,target_name,author_uuid,author_name,note,created_at) "
                                    + "VALUES(?,?,?,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                        insert.setString(1, targetId.toString());
                        insert.setString(2, safeTargetName);
                        insert.setString(3, actorId == null ? null : actorId.toString());
                        insert.setString(4, actorName);
                        insert.setString(5, note);
                        insert.setLong(6, System.currentTimeMillis());
                        insert.executeUpdate();
                        try (ResultSet keys = insert.getGeneratedKeys()) {
                            if (!keys.next()) throw new java.sql.SQLException("Player note insert did not return an ID");
                            return keys.getLong(1);
                        }
                    }
                });
            }).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo guardar la nota.", NamedTextColor.RED));
                else if (id == null || id == -1L) sender.sendMessage(Component.text("Jugador no encontrado en el historial.", NamedTextColor.RED));
                else if (id == -2L) sender.sendMessage(Component.text("Ese jugador alcanzó el límite de 500 notas.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Nota #" + id + " guardada.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                            "player-note.create", targetName, "SUCCESS", "note_id=" + id);
                }
            }));
        }

        private void list(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /note list <jugador>", NamedTextColor.YELLOW));
                return;
            }
            String targetName = args[1];
            resolve(targetName).thenCompose(target -> {
                if (target == null) return CompletableFuture.completedFuture(null);
                UUID targetId = target.uuid();
                return plugin.database().supply(connection -> {
                    List<String> notes = new ArrayList<>();
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT id,author_name,note,created_at FROM sourcecore_player_notes "
                                    + "WHERE target_uuid=? ORDER BY created_at DESC,id DESC LIMIT 50")) {
                        query.setString(1, targetId.toString());
                        try (ResultSet rows = query.executeQuery()) {
                            while (rows.next()) {
                                String body = rows.getString(3);
                                if (body.length() > 240) body = body.substring(0, 240) + "…";
                                notes.add("#" + rows.getLong(1) + " " + rows.getString(2)
                                        + " (" + java.time.Instant.ofEpochMilli(rows.getLong(4)) + "): " + body);
                            }
                        }
                    }
                    return List.copyOf(notes);
                });
            }).whenComplete((notes, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudieron cargar las notas.", NamedTextColor.RED));
                else if (notes == null) sender.sendMessage(Component.text("Jugador no encontrado.", NamedTextColor.RED));
                else if (notes.isEmpty()) sender.sendMessage(Component.text("No hay notas para ese jugador.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Notas privadas de " + targetName + ":", NamedTextColor.GOLD));
                    notes.forEach(note -> sender.sendMessage(Component.text(note, NamedTextColor.YELLOW)));
                }
            }));
        }

        private void delete(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /note delete <id>", NamedTextColor.YELLOW));
                return;
            }
            long id;
            try { id = Long.parseLong(args[1]); }
            catch (NumberFormatException invalid) { sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED)); return; }
            if (id <= 0) {
                sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED));
                return;
            }
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            plugin.database().transaction(connection -> {
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_player_notes WHERE id=?")) {
                    delete.setLong(1, id);
                    return delete.executeUpdate();
                }
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo eliminar la nota.", NamedTextColor.RED));
                else if (deleted == 0) sender.sendMessage(Component.text("Nota no encontrada.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Nota eliminada.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                            "player-note.delete", Long.toString(id), "SUCCESS", "deleted");
                }
            }));
        }

        private void usage(CommandSender sender) {
            sender.sendMessage(Component.text("Uso: /note add <jugador> <nota> | /note list <jugador> | /note delete <id>", NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("add", "list", "delete").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2 && (args[0].equalsIgnoreCase("add") || args[0].equalsIgnoreCase("list"))) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            return List.of();
        }
    }
}

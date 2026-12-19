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

/** Persistent player-to-staff support tickets with bounded creation and threaded replies. */
public final class HelpopModule implements Module {
    private static final long COOLDOWN_MILLIS = 30_000L;
    private static final int MAX_MESSAGE = 1000;
    private final SourceCorePlugin plugin;
    private final ConcurrentHashMap<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    public HelpopModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "helpop"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new HelpopCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        cooldowns.clear();
    }

    private final class HelpopCommand extends SimpleCommand {
        private HelpopCommand() { super(plugin, "helpop", "sourcecore.helpop"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                sender.sendMessage(Component.text("Uso: /helpop <mensaje> | /helpop reply <id> <mensaje> | /helpop list [cantidad] | /helpop close <id>", NamedTextColor.YELLOW));
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reply" -> reply(sender, args);
                case "view" -> view(sender, args);
                case "list" -> list(sender, args);
                case "close" -> close(sender, args);
                default -> create(sender, args);
            }
        }

        private void create(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden abrir tickets.", NamedTextColor.RED));
                return;
            }
            String message = String.join(" ", args).trim();
            if (message.length() > MAX_MESSAGE) {
                player.sendMessage(Component.text("El mensaje no puede superar " + MAX_MESSAGE + " caracteres.", NamedTextColor.RED));
                return;
            }
            long now = System.currentTimeMillis();
            cooldowns.entrySet().removeIf(entry -> now - entry.getValue() >= COOLDOWN_MILLIS);
            Long previous = cooldowns.get(player.getUniqueId());
            if (previous != null && now - previous < COOLDOWN_MILLIS) {
                long remaining = Math.max(1, (COOLDOWN_MILLIS - (now - previous) + 999) / 1000);
                player.sendMessage(Component.text("Espera " + remaining + " s antes de abrir otro ticket.", NamedTextColor.RED));
                return;
            }
            cooldowns.put(player.getUniqueId(), now);
            UUID playerId = player.getUniqueId();
            String playerName = player.getName();
            plugin.database().transaction(connection -> {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_helpop_tickets WHERE player_uuid=? AND status IN ('OPEN','IN_PROGRESS')")) {
                    count.setString(1, playerId.toString());
                    try (ResultSet rows = count.executeQuery()) {
                        if (rows.next() && rows.getInt(1) >= 3) return -1L;
                    }
                }
                long id;
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_helpop_tickets(player_uuid,player_name,subject,created_at,updated_at) VALUES(?,?,?,?,?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, playerId.toString());
                    insert.setString(2, playerName);
                    insert.setString(3, message.length() > 100 ? message.substring(0, 100) : message);
                    insert.setLong(4, now);
                    insert.setLong(5, now);
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new java.sql.SQLException("HelpOP insert did not return an ID");
                        id = keys.getLong(1);
                    }
                }
                insertMessage(connection, id, playerId, playerName, false, message, now);
                return id;
            }).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    cooldowns.remove(player.getUniqueId(), now);
                    if (player.isOnline()) player.sendMessage(Component.text("No se pudo guardar tu solicitud.", NamedTextColor.RED));
                    plugin.getLogger().warning("HelpOP ticket creation failed: " + failure.getClass().getSimpleName());
                } else if (id == null || id < 0) {
                    cooldowns.remove(player.getUniqueId(), now);
                    if (player.isOnline()) player.sendMessage(Component.text("Ya tienes 3 solicitudes abiertas.", NamedTextColor.RED));
                } else {
                    if (player.isOnline()) player.sendMessage(Component.text("Solicitud #" + id + " enviada al equipo.", NamedTextColor.GREEN));
                    notifyStaff(Component.text("[HelpOP #" + id + "] " + player.getName() + ": " + message, NamedTextColor.GOLD));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "helpop.create", Long.toString(id), "SUCCESS", "ticket created");
                }
            }));
        }

        private void reply(CommandSender sender, String[] args) {
            if (args.length < 3) {
                sender.sendMessage(Component.text("Uso: /helpop reply <id> <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(sender, args[1]);
            if (id <= 0) return;
            String message = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
            if (message.isBlank() || message.length() > MAX_MESSAGE) {
                sender.sendMessage(Component.text("El mensaje debe tener entre 1 y " + MAX_MESSAGE + " caracteres.", NamedTextColor.RED));
                return;
            }
            boolean staff = sender.hasPermission("sourcecore.helpop.manage");
            UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            plugin.database().transaction(connection -> {
                String owner;
                String status;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT player_uuid,status FROM sourcecore_helpop_tickets WHERE id=?")) {
                    query.setLong(1, id);
                    try (ResultSet rows = query.executeQuery()) {
                        if (!rows.next()) return 0;
                        owner = rows.getString(1);
                        status = rows.getString(2);
                    }
                }
                if (!staff && (actor == null || !actor.toString().equals(owner))) return -1;
                if (!status.equals("OPEN") && !status.equals("IN_PROGRESS")) return -2;
                insertMessage(connection, id, actor, actorName, staff, message, System.currentTimeMillis());
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_helpop_tickets SET status='IN_PROGRESS',updated_at=?,"
                                + "assigned_uuid=CASE WHEN ?=1 THEN COALESCE(assigned_uuid,?) ELSE assigned_uuid END,"
                                + "assigned_name=CASE WHEN ?=1 THEN COALESCE(assigned_name,?) ELSE assigned_name END WHERE id=?")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setInt(2, staff ? 1 : 0);
                    update.setString(3, actor == null ? null : actor.toString());
                    update.setInt(4, staff ? 1 : 0);
                    update.setString(5, staff ? actorName : null);
                    update.setLong(6, id);
                    update.executeUpdate();
                }
                return 1;
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo enviar la respuesta.", NamedTextColor.RED));
                else if (result == null || result == 0) sender.sendMessage(Component.text("Ticket no encontrado.", NamedTextColor.RED));
                else if (result == -1) sender.sendMessage(Component.text("No puedes responder al ticket de otro jugador.", NamedTextColor.RED));
                else if (result == -2) sender.sendMessage(Component.text("El ticket está cerrado.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Respuesta enviada al ticket #" + id + ".", NamedTextColor.GREEN));
                    if (staff) notifyOwner(id, true, sender.getName(), message);
                    else notifyStaff(Component.text("[HelpOP #" + id + "] " + sender.getName()
                            + " respondió: " + message, NamedTextColor.AQUA));
                    if (plugin.audit() != null) plugin.audit().record(actor, sender.getName(),
                            "helpop.reply", Long.toString(id), "SUCCESS", staff ? "staff reply" : "player reply");
                }
            }));
        }

        private void view(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /helpop view <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(sender, args[1]);
            if (id <= 0) return;
            boolean staff = sender.hasPermission("sourcecore.helpop.manage");
            UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
            plugin.database().supply(connection -> {
                String owner;
                String playerName;
                String status;
                try (PreparedStatement ticket = connection.prepareStatement(
                        "SELECT player_uuid,player_name,status FROM sourcecore_helpop_tickets WHERE id=?")) {
                    ticket.setLong(1, id);
                    try (ResultSet row = ticket.executeQuery()) {
                        if (!row.next()) return null;
                        owner = row.getString(1);
                        playerName = row.getString(2);
                        status = row.getString(3);
                    }
                }
                if (!staff && (actor == null || !actor.toString().equals(owner))) return List.of("DENIED");
                List<String> transcript = new ArrayList<>();
                transcript.add("Ticket #" + id + " — " + playerName + " [" + status + "]");
                try (PreparedStatement messages = connection.prepareStatement(
                        "SELECT author_name,staff,message,created_at FROM sourcecore_helpop_messages "
                                + "WHERE ticket_id=? ORDER BY id ASC LIMIT 200")) {
                    messages.setLong(1, id);
                    try (ResultSet rows = messages.executeQuery()) {
                        while (rows.next()) {
                            String role = rows.getInt(2) == 1 ? "STAFF" : "PLAYER";
                            String body = rows.getString(3);
                            if (body.length() > 300) body = body.substring(0, 300) + "…";
                            transcript.add("[" + role + "] " + rows.getString(1) + ": " + body);
                        }
                    }
                }
                return List.copyOf(transcript);
            }).whenComplete((transcript, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cargar la conversación.", NamedTextColor.RED));
                else if (transcript == null) sender.sendMessage(Component.text("Ticket no encontrado.", NamedTextColor.RED));
                else if (transcript.size() == 1 && transcript.get(0).equals("DENIED")) {
                    sender.sendMessage(Component.text("No tienes acceso a ese ticket.", NamedTextColor.RED));
                } else transcript.forEach(line -> sender.sendMessage(Component.text(line, NamedTextColor.YELLOW)));
            }));
        }

        private void list(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.helpop.manage")) {
                sender.sendMessage(Component.text("No tienes permiso para consultar la cola de soporte.", NamedTextColor.RED));
                return;
            }
            int limit = 20;
            if (args.length > 1) {
                try { limit = Math.max(1, Math.min(50, Integer.parseInt(args[1]))); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Uso: /helpop list [cantidad]", NamedTextColor.YELLOW));
                    return;
                }
            }
            final int requested = limit;
            plugin.database().supply(connection -> {
                List<String> tickets = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,player_name,priority,status,subject FROM sourcecore_helpop_tickets "
                                + "WHERE status IN ('OPEN','IN_PROGRESS') ORDER BY "
                                + "CASE priority WHEN 'URGENT' THEN 0 WHEN 'HIGH' THEN 1 ELSE 2 END,created_at ASC LIMIT ?")) {
                    query.setInt(1, requested);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) tickets.add("#" + rows.getLong(1) + " " + rows.getString(2)
                                + " [" + rows.getString(3) + "/" + rows.getString(4) + "] " + rows.getString(5));
                    }
                }
                return List.copyOf(tickets);
            }).whenComplete((tickets, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cargar la cola de soporte.", NamedTextColor.RED));
                else if (tickets.isEmpty()) sender.sendMessage(Component.text("No hay tickets abiertos.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Solicitudes de soporte:", NamedTextColor.GOLD));
                    tickets.forEach(ticket -> sender.sendMessage(Component.text(ticket, NamedTextColor.YELLOW)));
                }
            }));
        }

        private void close(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.helpop.manage")) {
                sender.sendMessage(Component.text("No tienes permiso para cerrar tickets.", NamedTextColor.RED));
                return;
            }
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /helpop close <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(sender, args[1]);
            if (id <= 0) return;
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_helpop_tickets SET status='CLOSED',updated_at=? WHERE id=? AND status IN ('OPEN','IN_PROGRESS')")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setLong(2, id);
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cerrar el ticket.", NamedTextColor.RED));
                else if (updated == 0) sender.sendMessage(Component.text("No existe un ticket abierto con ese ID.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Ticket #" + id + " cerrado.", NamedTextColor.GREEN));
                    notifyOwner(id, true, sender.getName(), "Tu solicitud fue cerrada por el equipo.");
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "helpop.close", Long.toString(id), "SUCCESS", "ticket closed");
                }
            }));
        }

        private long parseId(CommandSender sender, String raw) {
            try {
                long id = Long.parseLong(raw);
                if (id > 0) return id;
            } catch (NumberFormatException ignored) { }
            sender.sendMessage(Component.text("ID de ticket inválido.", NamedTextColor.RED));
            return -1;
        }

        private void notifyOwner(long ticketId, boolean staff, String senderName, String message) {
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT player_uuid FROM sourcecore_helpop_tickets WHERE id=?")) {
                    query.setLong(1, ticketId);
                    try (ResultSet rows = query.executeQuery()) { return rows.next() ? rows.getString(1) : null; }
                }
            }).thenAccept(owner -> {
                if (owner == null) return;
                plugin.runSync(() -> {
                    Player player;
                    try { player = Bukkit.getPlayer(UUID.fromString(owner)); }
                    catch (IllegalArgumentException invalid) { return; }
                    if (player != null) player.sendMessage(Component.text(
                            "[HelpOP #" + ticketId + "] " + senderName + ": " + message,
                            staff ? NamedTextColor.GOLD : NamedTextColor.AQUA));
                });
            });
        }

        private void notifyStaff(Component message) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (player.hasPermission("sourcecore.helpop.manage")) player.sendMessage(message);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("reply", "view", "list", "close").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private static void insertMessage(java.sql.Connection connection, long ticketId, UUID author,
                                      String authorName, boolean staff, String message, long now)
            throws java.sql.SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_helpop_messages(ticket_id,author_uuid,author_name,staff,message,created_at) "
                        + "VALUES(?,?,?,?,?,?)")) {
            insert.setLong(1, ticketId);
            insert.setString(2, author == null ? null : author.toString());
            insert.setString(3, authorName);
            insert.setInt(4, staff ? 1 : 0);
            insert.setString(5, message);
            insert.setLong(6, now);
            insert.executeUpdate();
        }
    }
}

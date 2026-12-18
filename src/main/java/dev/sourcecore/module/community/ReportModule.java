package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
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

/**
 * Player reports with transactional quotas, duplicate prevention and a staff review queue.
 * Reports are evidence only; this module never applies punishments automatically.
 */
public final class ReportModule implements Module {
    private static final long COOLDOWN_MILLIS = 60_000L;
    private static final int MAX_REASON = 200;
    private static final int MAX_DESCRIPTION = 1000;
    private final SourceCorePlugin plugin;
    private final ConcurrentHashMap<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    public ReportModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "reports"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new ReportCommand(), new ReportsCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        cooldowns.clear();
    }

    private final class ReportCommand extends SimpleCommand {
        private ReportCommand() { super(plugin, "report", "sourcecore.report"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player reporter)) {
                sender.sendMessage(Component.text("Este comando solo puede usarse dentro del juego.", NamedTextColor.RED));
                return;
            }
            if (args.length < 2) {
                sender.sendMessage(Component.text("Uso: /report <jugador> <motivo>", NamedTextColor.YELLOW));
                return;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !target.isOnline()) {
                sender.sendMessage(Component.text("Ese jugador no está conectado.", NamedTextColor.RED));
                return;
            }
            if (target.getUniqueId().equals(reporter.getUniqueId())) {
                sender.sendMessage(Component.text("No puedes reportarte a ti mismo.", NamedTextColor.RED));
                return;
            }
            String reason = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim();
            if (reason.isBlank() || reason.length() > MAX_REASON) {
                sender.sendMessage(Component.text("El motivo debe tener entre 1 y " + MAX_REASON + " caracteres.", NamedTextColor.RED));
                return;
            }
            long now = System.currentTimeMillis();
            cooldowns.entrySet().removeIf(entry -> now - entry.getValue() >= COOLDOWN_MILLIS);
            Long previous = cooldowns.get(reporter.getUniqueId());
            if (previous != null && now - previous < COOLDOWN_MILLIS) {
                long remaining = Math.max(1, (COOLDOWN_MILLIS - (now - previous) + 999) / 1000);
                sender.sendMessage(Component.text("Espera " + remaining + " s antes de enviar otro reporte.", NamedTextColor.RED));
                return;
            }
            cooldowns.put(reporter.getUniqueId(), now);
            Location location = target.getLocation();
            UUID reporterId = reporter.getUniqueId();
            String reporterName = reporter.getName();
            UUID targetId = target.getUniqueId();
            String targetName = target.getName();
            String worldName = location.getWorld().getName();
            double reportX = location.getX();
            double reportY = location.getY();
            double reportZ = location.getZ();
            String description = "Ubicación al reportar: " + worldName + " "
                    + location.getBlockX() + " " + location.getBlockY() + " " + location.getBlockZ();
            plugin.database().transaction(connection -> {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_reports WHERE reporter_uuid=? AND status IN ('OPEN','IN_REVIEW')")) {
                    count.setString(1, reporterId.toString());
                    try (ResultSet rows = count.executeQuery()) {
                        if (rows.next() && rows.getInt(1) >= 3) return -1L;
                    }
                }
                try (PreparedStatement duplicate = connection.prepareStatement(
                        "SELECT id FROM sourcecore_reports WHERE reporter_uuid=? AND target_uuid=? "
                                + "AND status IN ('OPEN','IN_REVIEW') LIMIT 1")) {
                    duplicate.setString(1, reporterId.toString());
                    duplicate.setString(2, targetId.toString());
                    try (ResultSet rows = duplicate.executeQuery()) {
                        if (rows.next()) return -2L;
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_reports(reporter_uuid,reporter_name,target_uuid,target_name,reason,description,"
                                + "status,world,x,y,z,created_at,updated_at) VALUES(?,?,?,?,?,?,'OPEN',?,?,?,?,?,?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, reporterId.toString());
                    insert.setString(2, reporterName);
                    insert.setString(3, targetId.toString());
                    insert.setString(4, targetName);
                    insert.setString(5, reason);
                    insert.setString(6, description);
                    insert.setString(7, worldName);
                    insert.setDouble(8, reportX);
                    insert.setDouble(9, reportY);
                    insert.setDouble(10, reportZ);
                    insert.setLong(11, now);
                    insert.setLong(12, now);
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new java.sql.SQLException("Report insert did not return an ID");
                        return keys.getLong(1);
                    }
                }
            }).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    cooldowns.remove(reporter.getUniqueId(), now);
                    if (reporter.isOnline()) reporter.sendMessage(Component.text("No se pudo guardar el reporte. Inténtalo de nuevo.", NamedTextColor.RED));
                    plugin.getLogger().warning("Report submission failed: " + failure.getClass().getSimpleName());
                    return;
                }
                if (id == null || id < 0) {
                    cooldowns.remove(reporter.getUniqueId(), now);
                    if (reporter.isOnline()) reporter.sendMessage(Component.text(
                            id != null && id == -1 ? "Ya tienes demasiados reportes abiertos." : "Ya tienes un reporte abierto contra ese jugador.",
                            NamedTextColor.RED));
                    return;
                }
                if (reporter.isOnline()) reporter.sendMessage(Component.text("Reporte #" + id + " enviado. El equipo lo revisará.", NamedTextColor.GREEN));
                for (Player staff : Bukkit.getOnlinePlayers()) {
                    if (staff.hasPermission("sourcecore.reports.manage")) {
                        staff.sendMessage(Component.text("[Reporte #" + id + "] " + reporterName
                                + " reportó a " + targetName + ": " + reason, NamedTextColor.GOLD));
                    }
                }
                if (plugin.audit() != null) plugin.audit().record(reporter.getUniqueId(), reporterName,
                        "report.create", targetId.toString(), "SUCCESS", "#" + id + " " + reason);
            }));
        }

        private void notifyReporter(long reportId, String message) {
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT reporter_uuid FROM sourcecore_reports WHERE id=?")) {
                    query.setLong(1, reportId);
                    try (ResultSet row = query.executeQuery()) { return row.next() ? row.getString(1) : null; }
                }
            }).thenAccept(owner -> {
                if (owner == null) return;
                plugin.runSync(() -> {
                    try {
                        Player reporter = Bukkit.getPlayer(UUID.fromString(owner));
                        if (reporter != null && reporter.isOnline()) {
                            reporter.sendMessage(Component.text(message, NamedTextColor.GREEN));
                        }
                    } catch (IllegalArgumentException invalid) {
                        plugin.getLogger().warning("Report " + reportId + " has an invalid reporter UUID.");
                    }
                });
            });
        }

        private void claim(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /reports claim <id>", NamedTextColor.YELLOW));
                return;
            }
            long id;
            try { id = Long.parseLong(args[1]); }
            catch (NumberFormatException invalid) { sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED)); return; }
            if (id <= 0) { sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED)); return; }
            String actor = sender instanceof Player player ? player.getUniqueId().toString() : null;
            String actorName = sender.getName();
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_reports SET status='IN_REVIEW',assigned_uuid=?,assigned_name=?,updated_at=? "
                                + "WHERE id=? AND status IN ('OPEN','IN_REVIEW') AND (assigned_uuid IS NULL OR assigned_uuid=?)")) {
                    update.setString(1, actor);
                    update.setString(2, actorName);
                    update.setLong(3, System.currentTimeMillis());
                    update.setLong(4, id);
                    update.setString(5, actor);
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo reclamar el reporte.", NamedTextColor.RED));
                else if (updated == 0) sender.sendMessage(Component.text("Reporte inexistente, cerrado o asignado a otro miembro del equipo.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Reporte #" + id + " asignado a " + sender.getName() + ".", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "report.claim", Long.toString(id), "SUCCESS", "assigned");
                }
            }));
        }

        private void view(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /reports view <id>", NamedTextColor.YELLOW));
                return;
            }
            long id;
            try { id = Long.parseLong(args[1]); }
            catch (NumberFormatException invalid) { sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED)); return; }
            if (id <= 0) { sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED)); return; }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT reporter_name,target_name,reason,description,status,assigned_name,world,x,y,z,resolution "
                                + "FROM sourcecore_reports WHERE id=?")) {
                    query.setLong(1, id);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        String location = row.getString(7) == null ? "desconocida"
                                : row.getString(7) + " " + row.getDouble(8) + " " + row.getDouble(9) + " " + row.getDouble(10);
                        return List.of("Reporte #" + id + " — " + row.getString(5),
                                "Reportante: " + row.getString(1) + " | Objetivo: " + row.getString(2),
                                "Motivo: " + row.getString(3),
                                "Detalles: " + (row.getString(4) == null ? "-" : row.getString(4)),
                                "Ubicación: " + location,
                                "Asignado: " + (row.getString(6) == null ? "-" : row.getString(6)),
                                "Resolución: " + (row.getString(11) == null ? "-" : row.getString(11)));
                    }
                }
            }).whenComplete((details, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo consultar el reporte.", NamedTextColor.RED));
                else if (details == null) sender.sendMessage(Component.text("Reporte no encontrado.", NamedTextColor.RED));
                else details.forEach(line -> sender.sendMessage(Component.text(line, NamedTextColor.YELLOW)));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class ReportsCommand extends SimpleCommand {
        private ReportsCommand() { super(plugin, "reports", "sourcecore.reports.manage"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 0 && args[0].equalsIgnoreCase("claim")) {
                claim(sender, args);
                return;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("view")) {
                view(sender, args);
                return;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("close")) {
                if (args.length < 3) {
                    sender.sendMessage(Component.text("Uso: /reports close <id> <resolución>", NamedTextColor.YELLOW));
                    return;
                }
                long id;
                try { id = Long.parseLong(args[1]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("ID inválido.", NamedTextColor.RED));
                    return;
                }
                String resolution = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
                if (id <= 0 || resolution.isBlank() || resolution.length() > 500) {
                    sender.sendMessage(Component.text("ID o resolución inválidos.", NamedTextColor.RED));
                    return;
                }
                UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
                String actorName = sender.getName();
                plugin.database().transaction(connection -> {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_reports SET status='RESOLVED',resolution=?,assigned_uuid=?,assigned_name=?,updated_at=? "
                                    + "WHERE id=? AND status IN ('OPEN','IN_REVIEW')")) {
                        update.setString(1, resolution);
                        update.setString(2, actorId == null ? null : actorId.toString());
                        update.setString(3, actorName);
                        update.setLong(4, System.currentTimeMillis());
                        update.setLong(5, id);
                        return update.executeUpdate();
                    }
                }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                    if (failure != null) sender.sendMessage(Component.text("Error al actualizar el reporte.", NamedTextColor.RED));
                    else if (updated == 0) sender.sendMessage(Component.text("No existe un reporte abierto con ese ID.", NamedTextColor.RED));
                    else {
                        sender.sendMessage(Component.text("Reporte #" + id + " resuelto.", NamedTextColor.GREEN));
                        notifyReporter(id, "Tu reporte #" + id + " fue revisado y marcado como resuelto.");
                        if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                sender.getName(), "report.resolve", Long.toString(id), "SUCCESS", resolution);
                    }
                }));
                return;
            }
            int limit = 20;
            if (args.length > 0) {
                try { limit = Math.max(1, Math.min(50, Integer.parseInt(args[0]))); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Uso: /reports [cantidad] | /reports close <id> <resolución>", NamedTextColor.YELLOW));
                    return;
                }
            }
            final int requested = limit;
            plugin.database().supply(connection -> {
                List<String> lines = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,reporter_name,target_name,reason,status,created_at FROM sourcecore_reports "
                                + "WHERE status IN ('OPEN','IN_REVIEW') ORDER BY created_at ASC,id ASC LIMIT ?")) {
                    query.setInt(1, requested);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) lines.add("#" + rows.getLong(1) + " " + rows.getString(2)
                                + " -> " + rows.getString(3) + " [" + rows.getString(5) + "] "
                                + rows.getString(4));
                    }
                }
                return List.copyOf(lines);
            }).whenComplete((lines, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo consultar la cola de reportes.", NamedTextColor.RED));
                else if (lines.isEmpty()) sender.sendMessage(Component.text("No hay reportes pendientes.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Reportes pendientes (" + lines.size() + "):", NamedTextColor.GOLD));
                    lines.forEach(line -> sender.sendMessage(Component.text(line, NamedTextColor.YELLOW)));
                    sender.sendMessage(Component.text("Usa /reports close <id> <resolución> para cerrar un reporte.", NamedTextColor.GRAY));
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("claim", "view", "close", "10", "20", "50").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }
}

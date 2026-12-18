package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Private messaging, persistent ignore controls and permission-gated staff chat. */
public final class SocialChatModule implements Module, Listener {
    private static final long MESSAGE_INTERVAL_MILLIS = 750L;
    private static final int MAX_MESSAGE = 512;
    private final SourceCorePlugin plugin;
    private final Map<UUID, UUID> replies = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMessage = new ConcurrentHashMap<>();

    public SocialChatModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new MessageCommand(), new ReplyCommand(),
                new IgnoreCommand(), new StaffChatCommand());
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        replies.clear();
        lastMessage.clear();
    }

    private boolean rateAllowed(Player player) {
        long now = System.currentTimeMillis();
        lastMessage.entrySet().removeIf(entry -> now - entry.getValue() > MESSAGE_INTERVAL_MILLIS * 4);
        Long previous = lastMessage.get(player.getUniqueId());
        if (previous != null && now - previous < MESSAGE_INTERVAL_MILLIS) return false;
        lastMessage.put(player.getUniqueId(), now);
        return true;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        replies.remove(id);
        replies.entrySet().removeIf(entry -> entry.getValue().equals(id));
        lastMessage.remove(id);
    }

    private final class MessageCommand extends SimpleCommand {
        private MessageCommand() { super(plugin, "msg", "sourcecore.chat.private", "tell", "whisper"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length < 2) {
                sender.sendMessage(Component.text("Uso: /msg <jugador> <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !target.isOnline()) {
                sender.sendMessage(Component.text("Ese jugador no está conectado.", NamedTextColor.RED));
                return;
            }
            if (sender instanceof Player player) {
                if (player.getUniqueId().equals(target.getUniqueId())) {
                    sender.sendMessage(Component.text("No puedes enviarte un mensaje privado.", NamedTextColor.RED));
                    return;
                }
                if (!rateAllowed(player)) {
                    sender.sendMessage(Component.text("Espera un momento antes de enviar otro mensaje.", NamedTextColor.RED));
                    return;
                }
            }
            String message = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim();
            if (message.isBlank() || message.length() > MAX_MESSAGE) {
                sender.sendMessage(Component.text("El mensaje debe tener entre 1 y " + MAX_MESSAGE + " caracteres.", NamedTextColor.RED));
                return;
            }
            UUID senderId = sender instanceof Player player ? player.getUniqueId() : null;
            UUID targetId = target.getUniqueId();
            if (senderId == null) {
                deliver(sender, senderId, target, message);
                return;
            }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                    query.setString(1, targetId.toString());
                    query.setString(2, senderId.toString());
                    try (ResultSet rows = query.executeQuery()) { return rows.next(); }
                }
            }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo verificar la privacidad del destinatario.", NamedTextColor.RED));
                else if (Boolean.TRUE.equals(ignored)) sender.sendMessage(Component.text("Ese jugador no acepta tus mensajes privados.", NamedTextColor.RED));
                else deliver(sender, senderId, target, message);
            }));
        }

        private void deliver(CommandSender sender, UUID senderId, Player target, String message) {
            if (!target.isOnline()) {
                sender.sendMessage(Component.text("El jugador se desconectó antes de recibir el mensaje.", NamedTextColor.RED));
                return;
            }
            target.sendMessage(Component.text("[Privado] " + sender.getName() + " → tú: " + message, NamedTextColor.LIGHT_PURPLE));
            sender.sendMessage(Component.text("[Privado] Tú → " + target.getName() + ": " + message, NamedTextColor.LIGHT_PURPLE));
            if (senderId != null) {
                replies.put(senderId, target.getUniqueId());
                replies.put(target.getUniqueId(), senderId);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class ReplyCommand extends SimpleCommand {
        private ReplyCommand() { super(plugin, "reply", "sourcecore.chat.private", "r"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("La consola debe usar /msg <jugador> <mensaje>.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0) {
                sender.sendMessage(Component.text("Uso: /reply <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            UUID targetId = replies.get(player.getUniqueId());
            Player target = targetId == null ? null : Bukkit.getPlayer(targetId);
            if (target == null || !target.isOnline()) {
                replies.remove(player.getUniqueId());
                sender.sendMessage(Component.text("No tienes una conversación reciente activa.", NamedTextColor.RED));
                return;
            }
            String message = String.join(" ", args).trim();
            if (message.isBlank() || message.length() > MAX_MESSAGE) {
                sender.sendMessage(Component.text("El mensaje debe tener entre 1 y " + MAX_MESSAGE + " caracteres.", NamedTextColor.RED));
                return;
            }
            if (!rateAllowed(player)) {
                sender.sendMessage(Component.text("Espera un momento antes de enviar otro mensaje.", NamedTextColor.RED));
                return;
            }
            UUID playerId = player.getUniqueId();
            UUID targetId = target.getUniqueId();
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                    query.setString(1, targetId.toString());
                    query.setString(2, playerId.toString());
                    try (ResultSet rows = query.executeQuery()) { return rows.next(); }
                }
            }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo verificar la privacidad del destinatario.", NamedTextColor.RED));
                else if (Boolean.TRUE.equals(ignored)) player.sendMessage(Component.text("Ese jugador no acepta tus mensajes privados.", NamedTextColor.RED));
                else {
                    if (!target.isOnline()) return;
                    target.sendMessage(Component.text("[Privado] " + player.getName() + " → tú: " + message, NamedTextColor.LIGHT_PURPLE));
                    player.sendMessage(Component.text("[Privado] Tú → " + target.getName() + ": " + message, NamedTextColor.LIGHT_PURPLE));
                    replies.put(player.getUniqueId(), target.getUniqueId());
                    replies.put(target.getUniqueId(), player.getUniqueId());
                }
            }));
        }
    }

    private final class IgnoreCommand extends SimpleCommand {
        private IgnoreCommand() { super(plugin, "ignore", "sourcecore.chat.ignore"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden administrar su lista de ignorados.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                UUID ownerId = player.getUniqueId();
                plugin.database().supply(connection -> {
                    List<String> ignored = new ArrayList<>();
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT ignored_uuid FROM sourcecore_chat_ignores WHERE owner_uuid=? ORDER BY created_at DESC LIMIT 100")) {
                        query.setString(1, ownerId.toString());
                        try (ResultSet rows = query.executeQuery()) { while (rows.next()) ignored.add(rows.getString(1)); }
                    }
                    return List.copyOf(ignored);
                }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) player.sendMessage(Component.text("No se pudo cargar tu lista de ignorados.", NamedTextColor.RED));
                    else if (ignored.isEmpty()) player.sendMessage(Component.text("No estás ignorando a nadie.", NamedTextColor.GRAY));
                    else {
                        player.sendMessage(Component.text("Jugadores ignorados (UUID):", NamedTextColor.GOLD));
                        ignored.forEach(id -> player.sendMessage(Component.text(id, NamedTextColor.YELLOW)));
                    }
                }));
                return;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || target.getUniqueId().equals(player.getUniqueId())) {
                sender.sendMessage(Component.text("Indica un jugador conectado distinto a ti.", NamedTextColor.RED));
                return;
            }
            UUID ownerId = player.getUniqueId();
            UUID ignoredId = target.getUniqueId();
            plugin.database().transaction(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                    query.setString(1, ownerId.toString());
                    query.setString(2, ignoredId.toString());
                    try (ResultSet rows = query.executeQuery()) {
                        if (rows.next()) {
                            try (PreparedStatement delete = connection.prepareStatement(
                                    "DELETE FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                                delete.setString(1, ownerId.toString());
                                delete.setString(2, ignoredId.toString());
                                delete.executeUpdate();
                            }
                            return false;
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_chat_ignores(owner_uuid,ignored_uuid,created_at) VALUES(?,?,?)")) {
                    insert.setString(1, ownerId.toString());
                    insert.setString(2, ignoredId.toString());
                    insert.setLong(3, System.currentTimeMillis());
                    insert.executeUpdate();
                }
                return true;
            }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo actualizar tu lista de ignorados.", NamedTextColor.RED));
                else player.sendMessage(Component.text(ignored ? "Ahora ignoras a " + target.getName() + "." : "Ya no ignoras a " + target.getName() + ".",
                        ignored ? NamedTextColor.YELLOW : NamedTextColor.GREEN));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> names = new ArrayList<>(List.of("list"));
                Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT)))
                        .forEach(names::add);
                return names;
            }
            return List.of();
        }
    }

    private final class StaffChatCommand extends SimpleCommand {
        private StaffChatCommand() { super(plugin, "staffchat", "sourcecore.chat.staff"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                sender.sendMessage(Component.text("Uso: /staffchat <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            String message = String.join(" ", args).trim();
            if (message.isBlank() || message.length() > MAX_MESSAGE) {
                sender.sendMessage(Component.text("Mensaje inválido.", NamedTextColor.RED));
                return;
            }
            Component formatted = Component.text("[Staff] " + sender.getName() + ": " + message, NamedTextColor.RED);
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (player.hasPermission("sourcecore.chat.staff")) player.sendMessage(formatted);
            }
            Bukkit.getConsoleSender().sendMessage(formatted);
            sender.sendMessage(Component.text("Mensaje enviado al chat del equipo.", NamedTextColor.GREEN));
            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                    sender.getName(), "chat.staff", "staff", "SUCCESS", "staff message sent");
        }
    }
}

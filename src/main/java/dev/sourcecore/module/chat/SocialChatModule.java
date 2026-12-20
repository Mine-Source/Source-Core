package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.chat.ChatLegacyImporter;
import dev.sourcecore.chat.ChatAttachmentService;
import dev.sourcecore.chat.DiscordWebhookBridge;
import dev.sourcecore.api.event.CosmeticJoinTitleEvent;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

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
    private final Map<UUID, String> selectedChannels = new ConcurrentHashMap<>();
    private BukkitTask mailPruneTask;
    private ChatAttachmentService mailAttachments;
    private DiscordWebhookBridge discordBridge;
    private ServiceRegistry.RegistrationHandle mailAttachmentRegistration;

    public SocialChatModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        // Queue the read-only legacy import before registering commands so subsequent
        // ignore-list reads/writes are serialized after it by the shared SQLite executor.
        ChatLegacyImporter.importFilterWordsConfig(plugin);
        ChatLegacyImporter.importCustomCommands(plugin);
        ChatLegacyImporter.importMotdConfig(plugin);
        ChatLegacyImporter.importChatFormatsConfig(plugin);
        ChatLegacyImporter.importJoinQuitConfig(plugin);
        ChatLegacyImporter.importIfPresent(plugin);
        ChatLegacyImporter.importMailIfPresent(plugin);
        ChatLegacyImporter.importMailAttachmentsIfPresent(plugin);
        if (plugin.configs().get("chat.yml").getBoolean("discord.enabled", false)) {
            discordBridge = new DiscordWebhookBridge(plugin);
            Bukkit.getPluginManager().registerEvents(discordBridge, plugin);
        }
        mailAttachments = new ChatAttachmentService(plugin);
        mailAttachmentRegistration = plugin.services().register(ChatAttachmentService.class, mailAttachments, id());
        Bukkit.getPluginManager().registerEvents(mailAttachments, plugin);
        plugin.commands().register(id(), new MessageCommand(), new ReplyCommand(),
                new IgnoreCommand(), new StaffChatCommand(), new MailCommand(),
                new ChannelCommand(), new ChannelMessageCommand());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        mailPruneTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::pruneMail,
                20L * 60L, 20L * 60L * 60L * 24L);
    }

    @Override
    public void disable() {
        if (mailAttachments != null) { HandlerList.unregisterAll(mailAttachments); mailAttachments = null; }
        if (discordBridge != null) { HandlerList.unregisterAll(discordBridge); discordBridge = null; }
        if (mailAttachmentRegistration != null) { mailAttachmentRegistration.close(); mailAttachmentRegistration = null; }
        if (mailPruneTask != null) {
            mailPruneTask.cancel();
            mailPruneTask = null;
        }
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        replies.clear();
        lastMessage.clear();
        selectedChannels.clear();
    }

    private boolean filterAllowed(Player player, String message) {
        dev.sourcecore.storage.PlayerData preferences = plugin.players().get(player.getUniqueId());
        if (preferences != null && !preferences.chatEnabled()) {
            plugin.messenger().send(player, "chat.preferences.public-disabled");
            return false;
        }
        ChatFilterModule filter = plugin.services().find(ChatFilterModule.class).orElse(null);
        if (filter != null && !filter.accept(player.getUniqueId(), message)) {
            player.sendMessage(Component.text("Tu mensaje fue bloqueado por el filtro de chat.", NamedTextColor.RED));
            return false;
        }
        return true;
    }

    private boolean rateAllowed(Player player) {
        long now = System.currentTimeMillis();
        lastMessage.entrySet().removeIf(entry -> now - entry.getValue() > MESSAGE_INTERVAL_MILLIS * 4);
        Long previous = lastMessage.get(player.getUniqueId());
        if (previous != null && now - previous < MESSAGE_INTERVAL_MILLIS) return false;
        lastMessage.put(player.getUniqueId(), now);
        return true;
    }

    private void pruneMail() {
        long cutoff = System.currentTimeMillis() - 90L * 24L * 60L * 60L * 1000L;
        plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_chat_mail WHERE created_at<? AND (read_at IS NOT NULL OR deleted_by_recipient=1)")) {
                delete.setLong(1, cutoff);
                return delete.executeUpdate();
            }
        }).exceptionally(failure -> {
            plugin.getLogger().warning("Offline mail retention cleanup failed: " + failure.getClass().getSimpleName());
            return 0;
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (mailAttachments != null) mailAttachments.recover(player);
        UUID owner = player.getUniqueId();
        plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE recipient_uuid=? "
                            + "AND deleted_by_recipient=0 AND read_at IS NULL")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) { return rows.next() ? rows.getInt(1) : 0; }
            }
        }).whenComplete((count, failure) -> plugin.runSync(() -> {
            if (failure == null && count != null && count > 0 && player.isOnline()) {
                player.sendMessage(Component.text("Tienes " + count + " mensajes pendientes. Usa /mail inbox.", NamedTextColor.GOLD));
            }
        }));
    }

    @EventHandler
    public void onCosmeticJoinTitle(CosmeticJoinTitleEvent event) {
        Player player = event.player();
        if (event.title().isBlank() || !player.isOnline()) return;
        if ("all".equals(event.audience())) {
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                viewer.sendTitle(event.title(), event.subtitle(), 10, 60, 10);
            }
        } else {
            player.sendTitle(event.title(), event.subtitle(), 10, 60, 10);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        replies.remove(id);
        replies.entrySet().removeIf(entry -> entry.getValue().equals(id));
        lastMessage.remove(id);
        selectedChannels.remove(id);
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
            dev.sourcecore.storage.PlayerData preferences = plugin.players().get(target.getUniqueId());
            if (preferences != null && !preferences.privateMessages()) {
                plugin.messenger().send(sender, "chat.preferences.private-disabled");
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
                    dev.sourcecore.storage.PlayerData preferences = plugin.players().get(target.getUniqueId());
                    if (preferences != null && !preferences.privateMessages()) {
                        plugin.messenger().send(player, "chat.preferences.private-disabled");
                        return;
                    }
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
                            "SELECT COALESCE(p.name,i.ignored_uuid) FROM sourcecore_chat_ignores i "
                                    + "LEFT JOIN player_data p ON p.uuid=i.ignored_uuid "
                                    + "WHERE i.owner_uuid=? ORDER BY i.created_at DESC LIMIT 100")) {
                        query.setString(1, ownerId.toString());
                        try (ResultSet rows = query.executeQuery()) { while (rows.next()) ignored.add(rows.getString(1)); }
                    }
                    return List.copyOf(ignored);
                }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) player.sendMessage(Component.text("No se pudo cargar tu lista de ignorados.", NamedTextColor.RED));
                    else if (ignored.isEmpty()) player.sendMessage(Component.text("No estás ignorando a nadie.", NamedTextColor.GRAY));
                    else {
                        player.sendMessage(Component.text("Jugadores ignorados:", NamedTextColor.GOLD));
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

    private final class MailCommand extends SimpleCommand {
        private MailCommand() { super(plugin, "mail", "sourcecore.chat.mail"); }

        private record MailEntry(long id, String sender, String recipient, String message, long createdAt, Long readAt, boolean hasAttachment) { }
        private record MailSendResult(long id, UUID recipientId) { }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden usar el correo.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("inbox")) {
                inbox(player);
            } else if (args[0].equalsIgnoreCase("send")) {
                send(player, args);
            } else if (args[0].equalsIgnoreCase("attach")) {
                attach(player, args);
            } else if (args[0].equalsIgnoreCase("claim")) {
                claim(player, args);
            } else if (args[0].equalsIgnoreCase("read")) {
                read(player, args);
            } else if (args[0].equalsIgnoreCase("delete")) {
                delete(player, args);
            } else {
                player.sendMessage(Component.text("Uso: /mail send <jugador> <mensaje> | attach <jugador> <asunto>|<mensaje> | inbox | read <id> | claim <id> | delete <id>", NamedTextColor.YELLOW));
            }
        }

        private void send(Player sender, String[] args) {
            if (args.length < 3) {
                sender.sendMessage(Component.text("Uso: /mail send <jugador> <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            String recipientName = args[1];
            String message = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
            if (message.isBlank() || message.length() > 1000) {
                sender.sendMessage(Component.text("El mensaje debe tener entre 1 y 1000 caracteres.", NamedTextColor.RED));
                return;
            }
            if (!rateAllowed(sender)) {
                sender.sendMessage(Component.text("Espera un momento antes de enviar otro mensaje.", NamedTextColor.RED));
                return;
            }
            UUID senderId = sender.getUniqueId();
            String senderName = sender.getName();
            Player online = Bukkit.getPlayerExact(recipientName);
            java.util.concurrent.CompletableFuture<java.util.Optional<dev.sourcecore.storage.PlayerData>> recipientFuture;
            if (online != null) {
                if (online.getUniqueId().equals(senderId)) {
                    sender.sendMessage(Component.text("No puedes enviarte correo a ti mismo.", NamedTextColor.RED));
                    return;
                }
                recipientFuture = java.util.concurrent.CompletableFuture.completedFuture(
                        java.util.Optional.of(new dev.sourcecore.storage.PlayerData(online.getUniqueId(), online.getName())));
            } else {
                recipientFuture = plugin.players().repository().findByName(recipientName);
            }
            recipientFuture.thenCompose(found -> {
                if (found.isEmpty() || found.get().uuid().equals(senderId)) {
                    return java.util.concurrent.CompletableFuture.completedFuture(new MailSendResult(-1L, null));
                }
                UUID recipientId = found.get().uuid();
                String safeRecipientName = found.get().name();
                long now = System.currentTimeMillis();
                return plugin.database().transaction(connection -> {
                    try (PreparedStatement blocked = connection.prepareStatement(
                            "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                        blocked.setString(1, recipientId.toString());
                        blocked.setString(2, senderId.toString());
                        try (ResultSet rows = blocked.executeQuery()) {
                            if (rows.next()) return -3L;
                        }
                    }
                    try (PreparedStatement senderCount = connection.prepareStatement(
                            "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE sender_uuid=? AND created_at>=?")) {
                        senderCount.setString(1, senderId.toString());
                        senderCount.setLong(2, now - 86_400_000L);
                        try (ResultSet rows = senderCount.executeQuery()) {
                            if (rows.next() && rows.getInt(1) >= 100) return -4L;
                        }
                    }
                    try (PreparedStatement count = connection.prepareStatement(
                            "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE recipient_uuid=? "
                                    + "AND deleted_by_recipient=0 AND read_at IS NULL")) {
                        count.setString(1, recipientId.toString());
                        try (ResultSet rows = count.executeQuery()) {
                            if (rows.next() && rows.getInt(1) >= 100) return -2L;
                        }
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO sourcecore_chat_mail(sender_uuid,sender_name,recipient_uuid,recipient_name,message,created_at) "
                                    + "VALUES(?,?,?,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                        insert.setString(1, senderId.toString());
                        insert.setString(2, senderName);
                        insert.setString(3, recipientId.toString());
                        insert.setString(4, safeRecipientName);
                        insert.setString(5, message);
                        insert.setLong(6, now);
                        insert.executeUpdate();
                        try (ResultSet keys = insert.getGeneratedKeys()) {
                            if (!keys.next()) throw new java.sql.SQLException("Mail insert did not return an ID");
                            return keys.getLong(1);
                        }
                    }
                }).thenApply(id -> new MailSendResult(id, recipientId));
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo enviar el correo.", NamedTextColor.RED));
                else if (result == null || result.id() == -1L) sender.sendMessage(Component.text("No se encontró ese jugador en el historial del servidor.", NamedTextColor.RED));
                else if (result.id() == -2L) sender.sendMessage(Component.text("El destinatario tiene 100 mensajes sin leer.", NamedTextColor.RED));
                else if (result.id() == -3L) sender.sendMessage(Component.text("Ese jugador no acepta tu correo.", NamedTextColor.RED));
                else if (result.id() == -4L) sender.sendMessage(Component.text("Has alcanzado el límite de 100 correos enviados en 24 horas.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Correo #" + result.id() + " enviado.", NamedTextColor.GREEN));
                    Player recipient = result.recipientId() == null ? null : Bukkit.getPlayer(result.recipientId());
                    if (recipient != null && recipient.isOnline()) {
                        recipient.sendMessage(Component.text("Tienes un nuevo correo de " + senderName + ". Usa /mail inbox.", NamedTextColor.GOLD));
                    }
                }
            }));
        }

        private void attach(Player sender, String[] args) {
            if (args.length < 4) {
                sender.sendMessage(Component.text("Uso: /mail attach <jugador> <asunto>|<mensaje> (el adjunto es el objeto de tu mano).",
                        NamedTextColor.YELLOW));
                return;
            }
            if (!sender.hasPermission("sourcecore.chat.mail.attach")) {
                sender.sendMessage(Component.text("No tienes permiso para enviar adjuntos.", NamedTextColor.RED));
                return;
            }
            String joined = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
            int separator = joined.indexOf('|');
            if (separator < 1 || separator >= joined.length() - 1) {
                sender.sendMessage(Component.text("Separa el asunto y el mensaje con |.", NamedTextColor.YELLOW));
                return;
            }
            String subject = joined.substring(0, separator).trim();
            String body = joined.substring(separator + 1).trim();
            if (subject.isBlank() || body.isBlank() || subject.length() > 64 || body.length() > 500) {
                sender.sendMessage(Component.text("Asunto o mensaje inválido (máximo 64 y 500 caracteres).", NamedTextColor.RED));
                return;
            }
            if (!rateAllowed(sender) || !filterAllowed(sender, subject + " " + body)) {
                sender.sendMessage(Component.text("Espera antes de enviar otro correo o revisa el mensaje.", NamedTextColor.RED));
                return;
            }
            if (mailAttachments == null) {
                sender.sendMessage(Component.text("El sistema de adjuntos no está disponible.", NamedTextColor.RED));
                return;
            }
            mailAttachments.send(sender, args[1], subject, body).whenComplete((sent, failure) -> plugin.runSync(() -> {
                if (!sender.isOnline()) return;
                if (failure != null) {
                    plugin.getLogger().warning("SourceMail attachment send failed: " + failure.getMessage());
                    sender.sendMessage(Component.text("No se pudo enviar el adjunto; la operación quedó protegida para recuperación.", NamedTextColor.RED));
                } else if (!Boolean.TRUE.equals(sent)) {
                    sender.sendMessage(Component.text("No se pudo enviar. Comprueba el destinatario, el objeto en tu mano y los límites del buzón.", NamedTextColor.RED));
                }
            }));
        }

        private void claim(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /mail claim <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(player, args[1]);
            if (id <= 0) return;
            if (mailAttachments == null) {
                player.sendMessage(Component.text("El sistema de adjuntos no está disponible.", NamedTextColor.RED));
                return;
            }
            mailAttachments.claim(player, id).whenComplete((claimed, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    plugin.getLogger().warning("SourceMail attachment claim failed: " + failure.getMessage());
                    player.sendMessage(Component.text("No se pudo reclamar el adjunto; se conservará para recuperación.", NamedTextColor.RED));
                } else if (!Boolean.TRUE.equals(claimed)) {
                    player.sendMessage(Component.text("Adjunto no disponible, correo ajeno o inventario lleno.", NamedTextColor.RED));
                }
            }));
        }

        private void inbox(Player player) {
            UUID owner = player.getUniqueId();
            plugin.database().supply(connection -> {
                List<MailEntry> entries = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT m.id,m.sender_name,m.recipient_name,m.message,m.created_at,m.read_at,"
                                + "EXISTS(SELECT 1 FROM sourcecore_chat_mail_attachments a WHERE a.mail_id=m.id "
                                + "AND a.state IN ('AVAILABLE','CLAIM_PREPARED','CLAIM_ADDED')) "
                                + "FROM sourcecore_chat_mail m WHERE m.recipient_uuid=? AND m.deleted_by_recipient=0 "
                                + "ORDER BY m.created_at DESC LIMIT 50")) {
                    query.setString(1, owner.toString());
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) {
                            long read = rows.getLong(6);
                            Long readAt = rows.wasNull() ? null : read;
                            entries.add(new MailEntry(rows.getLong(1), rows.getString(2), rows.getString(3),
                                    rows.getString(4), rows.getLong(5), readAt, rows.getInt(7) == 1));
                        }
                    }
                }
                return List.copyOf(entries);
            }).whenComplete((entries, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo cargar tu bandeja.", NamedTextColor.RED));
                else if (entries.isEmpty()) player.sendMessage(Component.text("No tienes correo.", NamedTextColor.GRAY));
                else {
                    player.sendMessage(Component.text("Correo (máximo 50 recientes):", NamedTextColor.GOLD));
                    for (MailEntry entry : entries) {
                        player.sendMessage(Component.text("#" + entry.id() + " " + entry.sender()
                                + (entry.readAt() == null ? " [NUEVO]" : " [leído]")
                                + (entry.hasAttachment() ? " [ADJUNTO]" : "") + ": "
                                + (entry.message().length() > 80 ? entry.message().substring(0, 80) + "…" : entry.message()),
                                entry.readAt() == null ? NamedTextColor.YELLOW : NamedTextColor.GRAY));
                    }
                }
            }));
        }

        private void read(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /mail read <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(player, args[1]);
            if (id <= 0) return;
            UUID owner = player.getUniqueId();
            String playerName = player.getName();
            plugin.database().transaction(connection -> {
                MailEntry entry;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT m.sender_name,m.message,m.created_at,"
                                + "EXISTS(SELECT 1 FROM sourcecore_chat_mail_attachments a WHERE a.mail_id=m.id "
                                + "AND a.state IN ('AVAILABLE','CLAIM_PREPARED','CLAIM_ADDED')) "
                                + "FROM sourcecore_chat_mail m WHERE m.id=? AND m.recipient_uuid=? AND m.deleted_by_recipient=0")) {
                    query.setLong(1, id);
                    query.setString(2, owner.toString());
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        entry = new MailEntry(id, row.getString(1), playerName,
                                row.getString(2), row.getLong(3), System.currentTimeMillis(), row.getInt(4) == 1);
                    }
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_chat_mail SET read_at=COALESCE(read_at,?) WHERE id=? AND recipient_uuid=?")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setLong(2, id);
                    update.setString(3, owner.toString());
                    update.executeUpdate();
                }
                return entry;
            }).whenComplete((entry, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo leer ese correo.", NamedTextColor.RED));
                else if (entry == null) player.sendMessage(Component.text("Correo no encontrado.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text("Correo #" + id + " de " + entry.sender() + ":", NamedTextColor.GOLD));
                    player.sendMessage(Component.text(entry.message(), NamedTextColor.WHITE));
                    if (entry.hasAttachment()) player.sendMessage(Component.text(
                            "Este correo incluye un objeto adjunto. Usa /mail claim " + id + " para reclamarlo.",
                            NamedTextColor.GREEN));
                }
            }));
        }

        private void delete(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /mail delete <id>", NamedTextColor.YELLOW));
                return;
            }
            long id = parseId(player, args[1]);
            if (id <= 0) return;
            UUID owner = player.getUniqueId();
            plugin.database().transaction(connection -> {
                try (PreparedStatement attachment = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_chat_mail_attachments WHERE mail_id=? "
                                + "AND state NOT IN ('CLAIMED','ABORTED') LIMIT 1")) {
                    attachment.setLong(1, id);
                    try (ResultSet row = attachment.executeQuery()) {
                        if (row.next()) return -1;
                    }
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_chat_mail SET deleted_by_recipient=1 WHERE id=? AND recipient_uuid=? AND deleted_by_recipient=0")) {
                    update.setLong(1, id);
                    update.setString(2, owner.toString());
                    return update.executeUpdate();
                }
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo eliminar el correo.", NamedTextColor.RED));
                else if (deleted == -1) player.sendMessage(Component.text("Primero reclama el adjunto con /mail claim " + id + ".", NamedTextColor.YELLOW));
                else if (deleted == 0) player.sendMessage(Component.text("Correo no encontrado.", NamedTextColor.RED));
                else player.sendMessage(Component.text("Correo eliminado.", NamedTextColor.GREEN));
            }));
        }

        private long parseId(Player player, String raw) {
            try {
                long id = Long.parseLong(raw);
                if (id > 0) return id;
            } catch (NumberFormatException ignored) { }
            player.sendMessage(Component.text("ID de correo inválido.", NamedTextColor.RED));
            return -1;
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("send", "attach", "inbox", "read", "claim", "delete").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2 && args[0].equalsIgnoreCase("send")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            return List.of();
        }
    }

    private final class ChannelCommand extends SimpleCommand {
        private ChannelCommand() { super(plugin, "channel", "sourcecore.chat.channel"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden seleccionar un canal.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                player.sendMessage(Component.text("Canales: global, trade, help, staff.", NamedTextColor.GOLD));
                player.sendMessage(Component.text("Canal actual: " + selectedChannels.getOrDefault(player.getUniqueId(), "global"), NamedTextColor.YELLOW));
                return;
            }
            String channel = args[0].toLowerCase(Locale.ROOT);
            String permission = switch (channel) {
                case "global" -> "sourcecore.chat.channel";
                case "trade" -> "sourcecore.chat.channel.trade";
                case "help" -> "sourcecore.chat.channel.help";
                case "staff" -> "sourcecore.chat.staff";
                default -> null;
            };
            if (permission == null) {
                player.sendMessage(Component.text("Canal desconocido. Opciones: global, trade, help, staff.", NamedTextColor.RED));
                return;
            }
            if (!player.hasPermission(permission)) {
                player.sendMessage(Component.text("No tienes permiso para entrar a ese canal.", NamedTextColor.RED));
                return;
            }
            selectedChannels.put(player.getUniqueId(), channel);
            player.sendMessage(Component.text("Canal seleccionado: " + channel + ". Usa /ch <mensaje>.", NamedTextColor.GREEN));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("list", "global", "trade", "help", "staff").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class ChannelMessageCommand extends SimpleCommand {
        private ChannelMessageCommand() { super(plugin, "ch", "sourcecore.chat.channel"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden enviar mensajes a canales.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0) {
                player.sendMessage(Component.text("Uso: /ch <mensaje>", NamedTextColor.YELLOW));
                return;
            }
            if (!rateAllowed(player)) {
                player.sendMessage(Component.text("Espera un momento antes de enviar otro mensaje.", NamedTextColor.RED));
                return;
            }
            String channel = selectedChannels.getOrDefault(player.getUniqueId(), "global");
            String permission = switch (channel) {
                case "trade" -> "sourcecore.chat.channel.trade";
                case "help" -> "sourcecore.chat.channel.help";
                case "staff" -> "sourcecore.chat.staff";
                default -> "sourcecore.chat.channel";
            };
            if (!player.hasPermission(permission)) {
                selectedChannels.remove(player.getUniqueId());
                player.sendMessage(Component.text("Ya no tienes permiso para usar ese canal.", NamedTextColor.RED));
                return;
            }
            String message = String.join(" ", args).trim();
            if (message.isBlank() || message.length() > MAX_MESSAGE) {
                player.sendMessage(Component.text("El mensaje debe tener entre 1 y " + MAX_MESSAGE + " caracteres.", NamedTextColor.RED));
                return;
            }
            if (!filterAllowed(player, message)) return;
            NamedTextColor color = switch (channel) {
                case "trade" -> NamedTextColor.GOLD;
                case "help" -> NamedTextColor.AQUA;
                case "staff" -> NamedTextColor.RED;
                default -> NamedTextColor.WHITE;
            };
            Component formatted = Component.text("[" + channel.toUpperCase(Locale.ROOT) + "] " + player.getName() + ": " + message, color);
            for (Player recipient : Bukkit.getOnlinePlayers()) {
                boolean receives = switch (channel) {
                    case "trade" -> recipient.hasPermission("sourcecore.chat.channel.trade");
                    case "help" -> recipient.hasPermission("sourcecore.chat.channel.help");
                    case "staff" -> recipient.hasPermission("sourcecore.chat.staff");
                    default -> true;
                };
                if (receives) recipient.sendMessage(formatted);
            }
            Bukkit.getConsoleSender().sendMessage(formatted);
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
            if (sender instanceof Player player && !filterAllowed(player, message)) return;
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

package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.MailboxService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.Set;

/** Durable item delivery is a core service, independent of whether the economy UI is enabled. */
public final class MailboxModule implements Module {
    private final SourceCorePlugin plugin;
    private MailboxService mailbox;
    private ServiceRegistry.RegistrationHandle registration;

    public MailboxModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "mailbox"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        mailbox = new MailboxService(plugin);
        Bukkit.getPluginManager().registerEvents(mailbox, plugin);
        registration = plugin.services().register(MailboxService.class, mailbox, id());
        for (Player player : Bukkit.getOnlinePlayers()) mailbox.deliver(player);
    }

    @Override
    public void disable() {
        if (mailbox != null) HandlerList.unregisterAll(mailbox);
        if (registration != null) {
            registration.close();
            registration = null;
        }
        mailbox = null;
    }
}

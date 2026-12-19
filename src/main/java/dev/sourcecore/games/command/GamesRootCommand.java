package dev.sourcecore.games.command;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.command.CommandSender;

import java.util.List;

/** Adapts the legacy Games command tree to SourceCore's module-owned command lifecycle. */
public final class GamesRootCommand extends SimpleCommand {

    private final GamesCommand delegate;

    public GamesRootCommand(SourceCorePlugin core, SourceGamesRuntime runtime) {
        // The delegate performs command-specific permission checks, including console-only administration.
        super(core, "games", null);
        this.delegate = new GamesCommand(runtime);
    }

    @Override
    protected void run(CommandSender sender, String label, String[] args) {
        delegate.onCommand(sender, null, label, args);
    }

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        return delegate.onTabComplete(sender, null, "games", args);
    }
}

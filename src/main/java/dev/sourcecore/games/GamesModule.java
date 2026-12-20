package dev.sourcecore.games;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.games.command.GamesRootCommand;
import dev.sourcecore.games.listener.ArenaGuardListener;
import dev.sourcecore.games.listener.GameListener;

import java.util.Set;

/** Complete SourceGames domain hosted as an independently configurable SourceCore module. */
public final class GamesModule extends AbstractModule {

    private SourceGamesRuntime runtime;

    public GamesModule(SourceCorePlugin plugin) {
        super(plugin, "games");
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("mailbox");
    }

    @Override
    protected void start() {
        runtime = new SourceGamesRuntime(plugin);
        runtime.enable();

        listen(new GameListener(runtime));
        listen(new ArenaGuardListener(runtime));
        listen(runtime.menus());
        listen(runtime.chat());
        commands(new GamesRootCommand(plugin, runtime));
    }

    @Override
    protected void stop() {
        if (runtime != null) {
            runtime.disable();
            runtime = null;
        }
    }

    @Override
    public void reload() {
        if (runtime != null) runtime.reloadAll();
    }
}

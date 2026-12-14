package dev.sourcecore.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class CommandRegistryTest {

    @Test
    void rejectsCommandMapsThatCannotBeCleanedSafely() {
        CommandMap unsupportedMap = mock(CommandMap.class);

        assertThrows(IllegalStateException.class,
                () -> CommandRegistry.knownCommands(unsupportedMap));
    }
}

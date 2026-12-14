package dev.sourcecore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.md_5.bungee.api.chat.BaseComponent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformTest {

    @Test
    void bungeeSerializationPreservesClickAndHoverEvents() {
        Component component = Component.text("Open setup")
                .clickEvent(ClickEvent.runCommand("/sourcecore setup"))
                .hoverEvent(HoverEvent.showText(Component.text("Open the setup wizard")));

        BaseComponent[] serialized = Platform.bungee(component);

        assertTrue(serialized.length > 0);
        assertEquals(net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND,
                serialized[0].getClickEvent().getAction());
        assertNotNull(serialized[0].getHoverEvent());
    }
}

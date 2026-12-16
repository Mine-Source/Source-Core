package dev.sourcecore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent.Action;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformTest {

    @Test
    void spigotSerializationPreservesClickAndHoverEvents() {
        Component component = Component.text("Open setup")
                .clickEvent(ClickEvent.runCommand("/sourcecore setup"))
                .hoverEvent(HoverEvent.showText(Component.text("Open the setup wizard")));

        System.out.println("SOURCE_ADVENTURE_JSON=" + net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson().serialize(component));
        BaseComponent[] serialized = Platform.spigotComponents(component);
        System.out.println("SPIGOT_COMPONENTS=" + java.util.Arrays.toString(serialized));

        assertTrue(serialized.length > 0);
        net.md_5.bungee.api.chat.ClickEvent click = findClick(serialized);
        assertNotNull(click, "Serialized component must retain its click event");
        assertEquals(Action.RUN_COMMAND, click.getAction());
        assertEquals("/sourcecore setup", click.getValue());
        assertNotNull(findHover(serialized), "Serialized component must retain its hover event");
    }

    private static net.md_5.bungee.api.chat.ClickEvent findClick(BaseComponent[] components) {
        for (BaseComponent component : components) {
            net.md_5.bungee.api.chat.ClickEvent found = findClick(component);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static net.md_5.bungee.api.chat.ClickEvent findClick(BaseComponent component) {
        if (component.getClickEvent() != null) {
            return component.getClickEvent();
        }
        List<BaseComponent> extra = component.getExtra();
        if (extra != null) {
            for (BaseComponent child : extra) {
                net.md_5.bungee.api.chat.ClickEvent found = findClick(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static net.md_5.bungee.api.chat.HoverEvent findHover(BaseComponent[] components) {
        for (BaseComponent component : components) {
            net.md_5.bungee.api.chat.HoverEvent found = findHover(component);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static net.md_5.bungee.api.chat.HoverEvent findHover(BaseComponent component) {
        if (component.getHoverEvent() != null) {
            return component.getHoverEvent();
        }
        List<BaseComponent> extra = component.getExtra();
        if (extra != null) {
            for (BaseComponent child : extra) {
                net.md_5.bungee.api.chat.HoverEvent found = findHover(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}

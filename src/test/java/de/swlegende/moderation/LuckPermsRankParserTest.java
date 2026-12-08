package de.swlegende.moderation;

import de.swlegende.moderation.listener.LuckPermsRankLogListener;
import de.swlegende.moderation.listener.LuckPermsRankLogListener.ParsedRankAction;
import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.*;

class LuckPermsRankParserTest {

    @Test
    void parsesParentAddSetTempAndRemove() {
        ParsedRankAction add = LuckPermsRankLogListener.parseActionDescription("parent add builder");
        assertNotNull(add);
        assertFalse(add.removed());
        assertEquals("builder", add.groupName());
        assertEquals("lifetime", add.durationText());

        ParsedRankAction set = LuckPermsRankLogListener.parseActionDescription("parent set administrator");
        assertNotNull(set);
        assertFalse(set.removed());
        assertEquals("administrator", set.groupName());
        assertEquals("lifetime", set.durationText());

        ParsedRankAction addTemp = LuckPermsRankLogListener.parseActionDescription("parent addtemp premium 7d accumulate");
        assertNotNull(addTemp);
        assertFalse(addTemp.removed());
        assertEquals("premium", addTemp.groupName());
        assertEquals("7d 0h 0m", addTemp.durationText());

        ParsedRankAction addTempMonths = LuckPermsRankLogListener.parseActionDescription("parent addtemp premium+ 3mo");
        assertNotNull(addTempMonths);
        assertFalse(addTempMonths.removed());
        assertEquals("premium+", addTempMonths.groupName());
        assertEquals("3M 0d 0h", addTempMonths.durationText());

        ParsedRankAction remove = LuckPermsRankLogListener.parseActionDescription("parent remove juniorbuilder");
        assertNotNull(remove);
        assertTrue(remove.removed());
        assertEquals("juniorbuilder", remove.groupName());
    }

    @Test
    void parsesWebEditorGroupChangesAndColors() {
        ParsedRankAction webAdd = LuckPermsRankLogListener.parseActionDescription("webeditor add group.content true");
        assertNotNull(webAdd);
        assertFalse(webAdd.removed());
        assertEquals("content", webAdd.groupName());
        assertEquals("lifetime", webAdd.durationText());

        ParsedRankAction webRemove = LuckPermsRankLogListener.parseActionDescription("webeditor remove group.seniorcontent true");
        assertNotNull(webRemove);
        assertTrue(webRemove.removed());
        assertEquals("seniorcontent", webRemove.groupName());

        assertNull(LuckPermsRankLogListener.parseActionDescription("webeditor add displayname.Admin true"));
        assertEquals("cheatwrld", LuckPermsRankLogListener.cleanActorName("cheatwrld@proxy"));

        assertEquals(new Color(0xFF3838), LuckPermsRankLogListener.extractColorFromPrefix("<gradient:#880000:#ff3838>Admin</gradient>"));
        assertEquals(new Color(0x55FFFF), LuckPermsRankLogListener.extractColorFromPrefix("&bDev"));
    }
}

package de.swlegende.moderation;

import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.config.ReasonTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigManagerTest {

    @Test
    void loadsDefaultConfigWithAllScreenshotReasons(@TempDir Path tempDir) throws Exception {
        ConfigManager config = new ConfigManager(tempDir, LoggerFactory.getLogger(ConfigManagerTest.class));
        config.load();

        assertEquals("www.swlegende.de/go/ea", config.getAppealUrl());
        assertEquals("SWLegende", config.getDiscordBrandName());
        assertEquals("sqlite", config.getDatabaseType());
        assertTrue(config.getPrefix().contains("Moderation"));
        assertEquals("1579643500972998716", config.getDiscordBanThreadsChannelId());
        assertEquals("1579643531390361620", config.getDiscordMuteThreadsChannelId());
        assertEquals("1579440929448923236", config.getDiscordBanLogChannelId());
        assertEquals("1579440931902324806", config.getDiscordMuteLogChannelId());
        assertTrue(config.getDiscordBrandIconUrl().endsWith("/assets/SWLegendeDE.png"));

        // Verify all 11 Ban Reasons from Screenshot 1
        Map<Integer, ReasonTemplate> bans = config.getBanReasons();
        assertEquals(11, bans.size());
        assertEquals("CLIENT-MODS", bans.get(1).name());
        assertEquals("∞", bans.get(1).formattedDuration());
        assertEquals("CLICK-MODS", bans.get(2).name());
        assertEquals("7d 0h 0m", bans.get(2).formattedDuration());
        assertEquals("SKIN", bans.get(3).name());
        assertEquals("5d 0h 0m", bans.get(3).formattedDuration());
        assertEquals("USERNAME", bans.get(4).name());
        assertEquals("1M 0d 0h", bans.get(4).formattedDuration());
        assertEquals("BUG-USING", bans.get(5).name());
        assertEquals("14d 0h 0m", bans.get(5).formattedDuration());
        assertEquals("TEAMING", bans.get(6).name());
        assertEquals("3d 0h 0m", bans.get(6).formattedDuration());
        assertEquals("BEHAVIOUR", bans.get(7).name());
        assertEquals("7d 0h 0m", bans.get(7).formattedDuration());
        assertEquals("ADVERTISING", bans.get(8).name());
        assertEquals("1M 0d 0h", bans.get(8).formattedDuration());
        assertEquals("HOUSE BAN", bans.get(9).name());
        assertEquals("∞", bans.get(9).formattedDuration());
        assertEquals("BAN BYPASS", bans.get(10).name());
        assertEquals("∞", bans.get(10).formattedDuration());
        assertEquals("ACCOUNT LIST", bans.get(11).name());
        assertEquals("∞", bans.get(11).formattedDuration());

        // Verify all 8 Mute Reasons from Screenshot 2
        Map<Integer, ReasonTemplate> mutes = config.getMuteReasons();
        assertEquals(8, mutes.size());
        assertEquals("SLIGHTLY", mutes.get(1).name());
        assertEquals("12h 0m 0s", mutes.get(1).formattedDuration());
        assertEquals("MEDIUM", mutes.get(2).name());
        assertEquals("7d 0h 0m", mutes.get(2).formattedDuration());
        assertEquals("HARD", mutes.get(3).name());
        assertEquals("1M 0d 0h", mutes.get(3).formattedDuration());
        assertEquals("EXTREME", mutes.get(4).name());
        assertEquals("∞", mutes.get(4).formattedDuration());
        assertEquals("ADVERTISING", mutes.get(5).name());
        assertEquals("7d 0h 0m", mutes.get(5).formattedDuration());
        assertEquals("SPAM", mutes.get(6).name());
        assertEquals("12h 0m 0s", mutes.get(6).formattedDuration());
        assertEquals("NICK DETECTION", mutes.get(7).name());
        assertEquals("12h 0m 0s", mutes.get(7).formattedDuration());
        assertEquals("MUTE BYPASS", mutes.get(8).name());
        assertEquals("∞", mutes.get(8).formattedDuration());

        // Verify Report-System config & Ping Roles
        assertTrue(config.isReportEnabled());
        assertEquals(60, config.getReportCooldownSeconds());
        assertEquals("1582035162999291986", config.getDiscordReportThreadsChannelId());
        assertEquals(
                java.util.List.of("1579441004187090954", "1579441007177502800"),
                config.getDiscordReportPingRoleIds()
        );
        assertEquals(7, config.getReportReasons().size());
        assertEquals("IRON_SWORD", config.getReportReasons().get(1).material());
        assertEquals("CLIENT-MODS", config.getReportReasons().get(1).key());
        assertEquals("PAPER", config.getReportReasons().get(2).material());
        assertEquals("CHAT", config.getReportReasons().get(2).key());
        assertEquals("PISTON", config.getReportReasons().get(3).material());
        assertEquals("BUG-USING", config.getReportReasons().get(3).key());
        assertTrue(config.findReportReason("CLIENT-MODS").isPresent());
        assertTrue(config.findReportReason("1").isPresent());
    }
}

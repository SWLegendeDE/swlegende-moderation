package de.swlegende.moderation;

import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.DatabaseManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.PlayerProfile;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.util.DurationUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseRepositoryTest {

    @Test
    void fullPunishmentAndNotifyLifecycleOnSqlite(@TempDir Path tempDir) throws Exception {
        Logger logger = LoggerFactory.getLogger(DatabaseRepositoryTest.class);
        ConfigManager config = new ConfigManager(tempDir, logger);
        config.load();

        DatabaseManager db = new DatabaseManager(config, logger);
        db.initialize();
        assertTrue(db.isHealthy());

        try {
            PunishmentRepository repo = new PunishmentRepository(db);
            UUID targetUuid = UUID.randomUUID();
            UUID staffUuid = UUID.randomUUID();
            long now = System.currentTimeMillis();

            // 1. Player upsert & case-insensitive lookup
            repo.upsertPlayer(targetUuid, "Limoxxxxx", "127.0.0.1", now);
            Optional<PlayerProfile> loadedProfile = repo.findPlayerByName("limoxxxxx");
            assertTrue(loadedProfile.isPresent());
            assertEquals(targetUuid, loadedProfile.get().uuid());
            assertEquals("Limoxxxxx", loadedProfile.get().username());

            // 2. Insert permanent ban
            Punishment banDraft = new Punishment(
                    0L, PunishmentType.BAN, targetUuid, "Limoxxxxx",
                    staffUuid, "stayzzzz", 1, "CLIENT-MODS",
                    DurationUtil.PERMANENT, now, null, true,
                    null, null, null, null, null, null
            );
            Punishment savedBan = repo.insertPunishment(banDraft);
            assertTrue(savedBan.id() > 0);
            assertTrue(savedBan.isPermanent());

            // 3. Save Discord Thread ID
            repo.updateDiscordThreadId(savedBan.id(), "123456789012345678");
            Punishment reloaded = repo.findById(savedBan.id()).orElseThrow();
            assertEquals("123456789012345678", reloaded.discordThreadId());

            // 4. Active ban lookup & active name list
            assertTrue(repo.findActivePunishment(targetUuid, PunishmentType.BAN, now).isPresent());
            assertEquals(List.of("Limoxxxxx"), repo.findActiveTargetNames(PunishmentType.BAN, now));

            // 5. Shorten ban from permanent to 1M
            long oneMonth = DurationUtil.MONTH_MS;
            repo.updateShortened(savedBan.id(), "CLIENT-MODS [VERKÜRZT]", oneMonth, now + oneMonth, "gommchenHD", now + 1000L);
            Punishment shortened = repo.findById(savedBan.id()).orElseThrow();
            assertEquals("CLIENT-MODS [VERKÜRZT]", shortened.reason());
            assertEquals("gommchenHD", shortened.shortenedBy());
            assertFalse(shortened.isPermanent());

            // 6. Remove (Unban)
            repo.markRemoved(savedBan.id(), "EinLiinus", now + 2000L, "Entbannungsantrag angenommen");
            assertTrue(repo.findActivePunishment(targetUuid, PunishmentType.BAN, now + 3000L).isEmpty());
            assertTrue(repo.findActiveTargetNames(PunishmentType.BAN, now + 3000L).isEmpty());

            // 7. History contains the record
            List<Punishment> history = repo.findHistory(targetUuid, 10);
            assertEquals(1, history.size());
            assertEquals("EinLiinus", history.get(0).removedBy());

            // 8. Notify setting persistence
            assertTrue(repo.getNotifySetting(staffUuid).isEmpty());
            repo.setNotifySetting(staffUuid, false);
            assertEquals(Optional.of(false), repo.getNotifySetting(staffUuid));
            repo.setNotifySetting(staffUuid, true);
            assertEquals(Optional.of(true), repo.getNotifySetting(staffUuid));

            // 9. Report lifecycle
            UUID reporterUuid = UUID.randomUUID();
            assertFalse(repo.hasOpenReport(reporterUuid, targetUuid));
            var savedReport = repo.insertReport(targetUuid, "El1xs_Crystxl", reporterUuid, "rllytim", "CLIENT-MODS", "KitFFA-1", now);
            assertTrue(savedReport.id() > 0);
            assertTrue(savedReport.isOpen());
            assertTrue(repo.hasOpenReport(reporterUuid, targetUuid));
            assertEquals(1, repo.findOpenReports(10).size());

            repo.updateReportDiscordInfo(savedReport.id(), "998877665544332211", "112233445566778899");
            var reloadedReport = repo.findReportById(savedReport.id()).orElseThrow();
            assertEquals("998877665544332211", reloadedReport.discordThreadId());
            assertEquals("112233445566778899", reloadedReport.discordMessageId());

            assertTrue(repo.updateReportStatusIngame(savedReport.id(), "ACCEPTED", "SWLegende", "ACCEPT", "Gebannt", now + 5000L));
            assertFalse(repo.hasOpenReport(reporterUuid, targetUuid));
            assertEquals(0, repo.findOpenReports(10).size());
            var closedReport = repo.findReportById(savedReport.id()).orElseThrow();
            assertTrue(closedReport.isClosed());
            assertEquals("ACCEPTED", closedReport.status());
        } finally {
            db.close();
        }
    }
}

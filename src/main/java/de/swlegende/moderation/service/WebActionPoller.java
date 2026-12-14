package de.swlegende.moderation.service;

import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.database.PunishmentRepository.WebAction;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.model.PlayerReport;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Synchronisiert Aktionen aus dem Web-Team-Dashboard (Entbannen, Entmuten, Verkürzen, Reports)
 * in Echtzeit auf den Velocity-Proxy, die Lobby und den Discord-Bot.
 */
public class WebActionPoller {

    private final ProxyServer server;
    private final PunishmentRepository repository;
    private final ModerationService moderationService;
    private final MessageService messages;
    private final NotifyService notifyService;
    private final ReportService reportService;
    private final DiscordBotService discordBot;
    private final Logger logger;

    private ScheduledExecutorService scheduler;

    public WebActionPoller(
            ProxyServer server,
            PunishmentRepository repository,
            ModerationService moderationService,
            MessageService messages,
            NotifyService notifyService,
            ReportService reportService,
            DiscordBotService discordBot,
            Logger logger
    ) {
        this.server = server;
        this.repository = repository;
        this.moderationService = moderationService;
        this.messages = messages;
        this.notifyService = notifyService;
        this.reportService = reportService;
        this.discordBot = discordBot;
        this.logger = logger;
    }

    public void start() {
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SWLegende-WebAction-Poller");
            t.setDaemon(true);
            return t;
        });
        this.scheduler.scheduleAtFixedRate(this::pollOnce, 2, 2, TimeUnit.SECONDS);
    }

    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private void pollOnce() {
        try {
            List<WebAction> actions = repository.findPendingWebActions();
            for (WebAction action : actions) {
                try {
                    processAction(action);
                } catch (Exception ex) {
                    logger.error("Fehler beim Verarbeiten von Web-Aktion #{}: {}", action.id(), ex.getMessage());
                } finally {
                    repository.markWebActionProcessed(action.id());
                }
            }
        } catch (Exception ex) {
            logger.debug("Web-Action-Poll Fehler: {}", ex.getMessage());
        }
    }

    private void processAction(WebAction action) throws Exception {
        String type = action.actionType() == null ? "" : action.actionType().toUpperCase();

        // Report-Aktionen nutzen punishment_id als report_id und benötigen keine Punishment-Zeile
        if ("REPORT_STATUS".equals(type)) {
            long reportId = action.punishmentId();
            Optional<PlayerReport> reportOpt = repository.findReportById(reportId);
            if (reportOpt.isEmpty()) {
                return;
            }
            PlayerReport report = reportOpt.get();
            discordBot.updateReportStatus(report, action.actorName());
            if ("ACCEPTED".equalsIgnoreCase(report.status())) {
                reportService.notifyReporterOfDecision(report, true);
            } else if ("DENIED".equalsIgnoreCase(report.status())) {
                reportService.notifyReporterOfDecision(report, false);
            }
            return;
        }

        Optional<Punishment> opt = repository.findById(action.punishmentId());
        if (opt.isEmpty()) {
            return;
        }
        Punishment p = opt.get();
        String actor = action.actorName() + " (Web)";

        switch (type) {
            case "UNBAN", "UNMUTE" -> {
                if (p.type() == PunishmentType.MUTE) {
                    moderationService.evictPlayer(p.targetUuid());
                    server.getPlayer(p.targetUuid()).ifPresent(player -> {
                        moderationService.syncUnmuteToBackend(player);
                        player.sendMessage(messages.prefixed("<green>Dein Chat-Ausschluss wurde über das Entbannungsportal aufgehoben."));
                    });
                    notifyService.notifyUnmute(p, actor);
                } else {
                    notifyService.notifyUnban(p, actor);
                }
                moderationService.refreshActiveNameCachesAsync();
                discordBot.logPunishmentRemoved(p, actor, action.note() != null ? action.note() : "Entbannungsantrag angenommen");
            }
            case "SHORTEN" -> {
                if (p.type() == PunishmentType.MUTE) {
                    moderationService.loadActiveMuteAsync(p.targetUuid());
                    notifyService.notifyShortenMute(p, actor);
                } else {
                    notifyService.notifyShortenBan(p, actor);
                }
                discordBot.logPunishmentShortened(p, actor);
            }
            case "NEW_APPEAL" -> {
                long appealId = 0L;
                String categoryLabel = "Entbannungsantrag";
                if (action.note() != null && !action.note().isBlank()) {
                    String[] parts = action.note().split("\\|", 2);
                    try {
                        appealId = Long.parseLong(parts[0].trim());
                    } catch (NumberFormatException ignored) {
                    }
                    if (parts.length > 1 && !parts[1].isBlank()) {
                        categoryLabel = parts[1].trim();
                    }
                }
                discordBot.logNewAppeal(p, appealId, categoryLabel);
            }
            case "APPEAL_STATUS" -> {
                long appealId = 0L;
                String status = "OPEN";
                String categoryLabel = "Entbannungsantrag";
                if (action.note() != null && !action.note().isBlank()) {
                    String[] parts = action.note().split("\\|", 3);
                    try {
                        appealId = Long.parseLong(parts[0].trim());
                    } catch (NumberFormatException ignored) {
                    }
                    if (parts.length > 1 && !parts[1].isBlank()) {
                        status = parts[1].trim();
                    }
                    if (parts.length > 2 && !parts[2].isBlank()) {
                        categoryLabel = parts[2].trim();
                    }
                }
                if (appealId > 0L) {
                    discordBot.updateAppealStatus(p, appealId, status, action.actorName(), categoryLabel);
                }
            }
            default -> {
            }
        }
    }
}

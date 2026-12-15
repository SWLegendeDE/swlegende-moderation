package de.swlegende.moderation.discord;

import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.PlayerReport;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.util.DurationUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.FileUpload;
import org.slf4j.Logger;

import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

/**
 * Integrierter Discord-Bot (JDA) direkt im Velocity-Plugin.
 *
 * Bildet das gesamte Discord-Logging exakt nach den Screenshots ab:
 * 1. Erstellt pro Ban/Mute einen Thread im jeweiligen Thread-Kanal ("Spieler-Timestamp")
 *    und postet darin das ausführliche Ban- bzw. Mute-Embed mit SWLegende-Branding und Spielerkopf.
 * 2. Postet kompakte farbige Log-Embeds im Ban-Log- bzw. Mute-Log-Kanal:
 *    - Rot (#FF0000): Ban / Mute
 *    - Grün (#00FF00): Unban / Unmute
 *    - Gelb (#FFCC00): Verkürzung (Shorten)
 * 3. Postet Updates bei Verkürzung oder Aufhebung zusätzlich direkt in den zugehörigen Fall-Thread.
 */
public class DiscordBotService {

    private static final Color COLOR_BAN_EMBED = new Color(0xE53935);
    private static final Color COLOR_MUTE_EMBED = new Color(0x0033FF);
    private static final Color COLOR_LOG_PUNISH = new Color(0xFF0000);
    private static final Color COLOR_LOG_REMOVE = new Color(0x00FF00);
    private static final Color COLOR_LOG_SHORTEN = new Color(0xFFCC00);

    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final ExecutorService executor;
    private final Logger logger;

    private volatile JDA jda;
    private volatile String activeToken = "";
    private volatile String statusMessage = "Nicht gestartet";

    public DiscordBotService(
            ConfigManager config,
            PunishmentRepository repository,
            ExecutorService executor,
            Logger logger
    ) {
        this.config = config;
        this.repository = repository;
        this.executor = executor;
        this.logger = logger;
    }

    /**
     * Lädt die Discord-Konfiguration neu, ohne eine bestehende, funktionierende Verbindung
     * unnötig zu trennen (nur bei Token-Änderung oder getrenntem Bot wird neu verbunden).
     */
    public synchronized void reload() {
        if (!config.isDiscordEnabled()) {
            shutdown();
            statusMessage = "Deaktiviert (discord.enabled=false)";
            return;
        }
        String newToken = config.getDiscordBotToken();
        if (isConnected() && newToken.equals(activeToken)) {
            try {
                jda.getPresence().setActivity(resolveActivity());
            } catch (Exception ignored) {
            }
            return;
        }
        start();
    }

    public synchronized void start() {
        shutdown();

        if (!config.isDiscordEnabled()) {
            statusMessage = "Deaktiviert (discord.enabled=false)";
            logger.info("Discord-Bot ist in der config.yml deaktiviert.");
            return;
        }

        String token = config.getDiscordBotToken();
        if (token.isEmpty() || token.equalsIgnoreCase("DEIN_DISCORD_BOT_TOKEN_HIER")) {
            statusMessage = "Kein Bot-Token konfiguriert";
            logger.warn("Discord-Bot wurde nicht gestartet: Bitte trage deinen Bot-Token in config.yml unter 'discord.bot-token' ein!");
            return;
        }

        try {
            statusMessage = "Verbinde...";
            JDA built = JDABuilder.createLight(token, EnumSet.noneOf(GatewayIntent.class))
                    .setActivity(resolveActivity())
                    .build();
            built.awaitReady();
            this.jda = built;
            this.activeToken = token;
            this.statusMessage = "Verbunden als " + built.getSelfUser().getAsTag();
            logger.info("Discord-Bot erfolgreich verbunden als {}!", built.getSelfUser().getAsTag());
        } catch (Exception ex) {
            this.jda = null;
            this.activeToken = "";
            this.statusMessage = "Fehler: " + ex.getMessage();
            logger.error("Discord-Bot konnte nicht gestartet werden: {}", ex.getMessage());
        }
    }

    public synchronized void shutdown() {
        if (jda != null) {
            try {
                jda.shutdownNow();
            } catch (Exception ex) {
                logger.warn("Fehler beim Herunterfahren des Discord-Bots: {}", ex.getMessage());
            } finally {
                jda = null;
                activeToken = "";
                statusMessage = "Gestoppt";
            }
        }
    }

    public boolean isConnected() {
        return jda != null && jda.getStatus() == JDA.Status.CONNECTED;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    private Activity resolveActivity() {
        String text = config.getDiscordActivityText();
        return switch (config.getDiscordActivityType()) {
            case "PLAYING" -> Activity.playing(text);
            case "LISTENING" -> Activity.listening(text);
            case "COMPETING" -> Activity.competing(text);
            default -> Activity.watching(text);
        };
    }

    // -------------------------------------------------------------------------
    // Ban & Mute Logging
    // -------------------------------------------------------------------------

    public void logPunishmentCreated(Punishment punishment) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }

        // 1. Thread erstellen & ausführliches Embed senden (Screenshots 3, 4, 5)
        String threadChannelId = punishment.type() == PunishmentType.BAN
                ? config.getDiscordBanThreadsChannelId()
                : config.getDiscordMuteThreadsChannelId();

        TextChannel threadParent = resolveTextChannel(current, threadChannelId, "Thread-Kanal");
        if (threadParent != null) {
            String threadName = buildThreadName(punishment);
            MessageEmbed detailedEmbed = buildDetailedPunishmentEmbed(punishment);

            threadParent.createThreadChannel(threadName).queue(
                    thread -> {
                        thread.sendMessageEmbeds(detailedEmbed).queue(
                                null,
                                err -> logger.warn("Konnte Detail-Embed nicht in Thread {} senden: {}", thread.getId(), err.getMessage())
                        );
                        executor.execute(() -> {
                            try {
                                repository.updateDiscordThreadId(punishment.id(), thread.getId());
                            } catch (SQLException ex) {
                                logger.error("Konnte Discord-Thread-ID für #{} nicht speichern", punishment.id(), ex);
                            }
                        });
                    },
                    err -> logger.warn("Konnte Discord-Thread '{}' in Kanal {} nicht erstellen: {}",
                            threadName, threadChannelId, err.getMessage())
            );
        }

        // 2. Kompakten Log-Eintrag senden (Screenshots 6 & 7)
        String logChannelId = punishment.type() == PunishmentType.BAN
                ? config.getDiscordBanLogChannelId()
                : config.getDiscordMuteLogChannelId();

        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Log-Kanal");
        if (logChannel != null) {
            String actionVerb = punishment.type() == PunishmentType.BAN ? "banned" : "muted";
            String line = String.format("%s %s %s [%s, %s]",
                    punishment.actorName(),
                    actionVerb,
                    punishment.targetName(),
                    punishment.reason(),
                    DurationUtil.formatDuration(punishment.durationMillis()));

            MessageEmbed compact = new EmbedBuilder()
                    .setColor(COLOR_LOG_PUNISH)
                    .setDescription(line)
                    .build();

            logChannel.sendMessageEmbeds(compact).queue(
                    null,
                    err -> logger.warn("Konnte Log-Embed nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }
    }

    public void logPunishmentRemoved(Punishment punishment, String actorName, String removeReason) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }

        // 1. Kompaktes grünes Log-Embed (Screenshots 6 & 7)
        String logChannelId = punishment.type() == PunishmentType.BAN
                ? config.getDiscordBanLogChannelId()
                : config.getDiscordMuteLogChannelId();

        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Log-Kanal");
        if (logChannel != null) {
            String actionVerb = punishment.type() == PunishmentType.BAN ? "unbanned" : "unmuted";
            String line = String.format("%s %s %s", actorName, actionVerb, punishment.targetName());
            MessageEmbed compact = new EmbedBuilder()
                    .setColor(COLOR_LOG_REMOVE)
                    .setDescription(line)
                    .build();
            logChannel.sendMessageEmbeds(compact).queue(
                    null,
                    err -> logger.warn("Konnte Unban/Unmute-Log nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }

        // 2. Update in bestehenden Fall-Thread posten (falls vorhanden)
        postThreadUpdate(current, punishment.discordThreadId(), buildRemovedThreadEmbed(punishment, actorName, removeReason), config.isDiscordArchiveOnRemove());
    }

    public void logPunishmentShortened(Punishment shortened, String actorName) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }

        // 1. Kompaktes gelbes Log-Embed (Screenshot 7)
        String logChannelId = shortened.type() == PunishmentType.BAN
                ? config.getDiscordBanLogChannelId()
                : config.getDiscordMuteLogChannelId();

        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Log-Kanal");
        if (logChannel != null) {
            String noun = shortened.type() == PunishmentType.BAN ? "ban" : "mute";
            String line = String.format("%s shortened %s of %s [%s, %s]",
                    actorName,
                    noun,
                    shortened.targetName(),
                    shortened.reason(),
                    DurationUtil.formatDuration(shortened.durationMillis()));

            MessageEmbed compact = new EmbedBuilder()
                    .setColor(COLOR_LOG_SHORTEN)
                    .setDescription(line)
                    .build();
            logChannel.sendMessageEmbeds(compact).queue(
                    null,
                    err -> logger.warn("Konnte Shorten-Log nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }

        // 2. Update in bestehenden Fall-Thread posten (falls vorhanden)
        postThreadUpdate(current, shortened.discordThreadId(), buildShortenedThreadEmbed(shortened, actorName), false);
    }

    public void logKick(String targetName, String actorName, String reason) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }
        String logChannelId = config.getDiscordKickLogChannelId();
        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Kick-Log-Kanal");
        if (logChannel != null) {
            String line = String.format("%s kicked %s [%s]", actorName, targetName, reason);
            MessageEmbed compact = new EmbedBuilder()
                    .setColor(new Color(0xFF8800))
                    .setDescription(line)
                    .build();
            logChannel.sendMessageEmbeds(compact).queue(
                    null,
                    err -> logger.warn("Konnte Kick-Log nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }
    }

    public void logRankChange(String description, Color rankColor) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }
        String logChannelId = config.getDiscordRankLogChannelId();
        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Rang-Log-Kanal");
        if (logChannel != null) {
            MessageEmbed embed = new EmbedBuilder()
                    .setColor(rankColor != null ? rankColor : new Color(0x95A5A6))
                    .setDescription(description)
                    .build();
            logChannel.sendMessageEmbeds(embed).queue(
                    null,
                    err -> logger.warn("Konnte Rang-Log nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }
    }

    public void logBuildToggle(String actorName, String targetName, String serverName, boolean enabled) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }
        String logChannelId = config.getDiscordBuildLogChannelId();
        TextChannel logChannel = resolveTextChannel(current, logChannelId, "Build-Log-Kanal");
        if (logChannel != null) {
            String line = String.format("%s toggled build mode of %s on server %s", actorName, targetName, serverName);
            MessageEmbed embed = new EmbedBuilder()
                    .setColor(enabled ? COLOR_LOG_REMOVE : COLOR_LOG_PUNISH)
                    .setDescription(line)
                    .build();
            logChannel.sendMessageEmbeds(embed).queue(
                    null,
                    err -> logger.warn("Konnte Build-Log nicht in Kanal {} senden: {}", logChannelId, err.getMessage())
            );
        }
    }

    public void logNewAppeal(Punishment punishment, long appealId, String categoryLabel) {
        JDA current = this.jda;
        if (current == null || punishment == null) {
            return;
        }
        String channelId = config.getDiscordAppealNotifyChannelId();
        TextChannel channel = resolveTextChannel(current, channelId, "Entbannungsantrag-Kanal");
        if (channel == null) {
            return;
        }

        StringBuilder pingLine = new StringBuilder();
        for (String roleId : config.getDiscordAppealPingRoleIds()) {
            String trimmed = roleId == null ? "" : roleId.trim();
            if (!trimmed.isEmpty()) {
                if (!pingLine.isEmpty()) {
                    pingLine.append(" ");
                }
                pingLine.append("<@&").append(trimmed).append(">");
            }
        }

        MessageEmbed embed = buildAppealEmbed(punishment, appealId, categoryLabel, "OPEN", null);
        java.util.function.Consumer<net.dv8tion.jda.api.entities.Message> saveMessageId = msg -> executor.execute(() -> {
            try {
                repository.updateAppealDiscordMessageId(appealId, msg.getId());
            } catch (SQLException ex) {
                logger.warn("Konnte Discord-Nachrichten-ID für Antrag #{} nicht speichern: {}", appealId, ex.getMessage());
            }
        });

        if (!pingLine.isEmpty()) {
            channel.sendMessage(pingLine.toString()).setEmbeds(embed).queue(
                    saveMessageId,
                    err -> logger.warn("Konnte Entbannungsantrag-Benachrichtigung nicht in Kanal {} senden: {}", channelId, err.getMessage())
            );
        } else {
            channel.sendMessageEmbeds(embed).queue(
                    saveMessageId,
                    err -> logger.warn("Konnte Entbannungsantrag-Benachrichtigung nicht in Kanal {} senden: {}", channelId, err.getMessage())
            );
        }
    }

    public void updateAppealStatus(Punishment punishment, long appealId, String status, String staffName, String categoryLabel) {
        JDA current = this.jda;
        if (current == null || punishment == null) {
            return;
        }
        String channelId = config.getDiscordAppealNotifyChannelId();
        TextChannel channel = resolveTextChannel(current, channelId, "Entbannungsantrag-Kanal");
        if (channel == null) {
            return;
        }

        try {
            java.util.Optional<String> msgIdOpt = repository.findAppealDiscordMessageId(appealId);
            if (msgIdOpt.isEmpty()) {
                return;
            }
            MessageEmbed updated = buildAppealEmbed(punishment, appealId, categoryLabel, status, staffName);
            channel.editMessageEmbedsById(msgIdOpt.get(), updated).queue(
                    null,
                    err -> logger.warn("Konnte Entbannungsantrag-Embed für Antrag #{} nicht aktualisieren: {}", appealId, err.getMessage())
            );
        } catch (SQLException ex) {
            logger.warn("Konnte Discord-Nachrichten-ID für Antrag #{} nicht laden: {}", appealId, ex.getMessage());
        }
    }

    private MessageEmbed buildAppealEmbed(
            Punishment punishment,
            long appealId,
            String categoryLabel,
            String status,
            String staffName
    ) {
        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        String avatarUrl = buildAvatarUrl(punishment);

        boolean isBan = punishment.type() == PunishmentType.BAN;
        String durationText = punishment.isPermanent()
                ? "Permanent"
                : DurationUtil.formatDuration(punishment.durationMillis());
        String untilText = punishment.isPermanent()
                ? "Permanent"
                : DurationUtil.formatTimestamp(punishment.expiresAt(), config.getZoneId());

        String normalizedStatus = status == null ? "OPEN" : status.toUpperCase();
        Color embedColor;
        String statusText;
        String staffSuffix = (staffName != null && !staffName.isBlank()) ? " (von " + staffName + ")" : "";
        switch (normalizedStatus) {
            case "IN_PROGRESS" -> {
                embedColor = new Color(0xF59E0B);
                statusText = "\uD83D\uDFE1 Bereits geclaimt" + staffSuffix;
            }
            case "ACCEPTED" -> {
                embedColor = new Color(0x22C55E);
                statusText = "\u2705 Angenommen" + staffSuffix;
            }
            case "SHORTENED" -> {
                embedColor = new Color(0xF59E0B);
                statusText = "\u23F1 Verkürzt" + staffSuffix;
            }
            case "DENIED" -> {
                embedColor = new Color(0xEF4444);
                statusText = "\u274C Abgelehnt" + staffSuffix;
            }
            default -> {
                embedColor = new Color(0x00D084);
                statusText = "\uD83D\uDFE2 Offen";
            }
        }

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(embedColor)
                .setAuthor(brandName, null, iconUrl)
                .setTitle("Neuer Entbannungsantrag (#" + appealId + ")")
                .setDescription("Ein Spieler hat einen neuen Entbannungsantrag im Portal eingereicht.")
                .addField("Status", statusText, false)
                .addField("Spieler", punishment.targetName(), true)
                .addField("Typ", isBan ? "Bann" : "Chatbann", true)
                .addField("Art des Antrags", categoryLabel, true)
                .addField(isBan ? "Gebannt für" : "Gemutet für", punishment.reason(), true)
                .addField("Zeitraum", durationText + (punishment.isPermanent() ? "" : "\n(bis " + untilText + ")"), true)
                .addField("Straf-ID", "#" + punishment.id(), true)
                .addField("Team-Dashboard", "[Antrag im Panel öffnen](https://swlegende.de/ea/staff)", false)
                .setFooter(footerText, iconUrl)
                .setTimestamp(Instant.now());

        if (avatarUrl != null) {
            eb.setThumbnail(avatarUrl);
        }
        return eb.build();
    }

    public void logChatlog(
            long snapshotId,
            UUID targetUuid,
            String targetName,
            String actorName,
            List<PunishmentRepository.ChatMessageRecord> messages
    ) {
        JDA current = this.jda;
        if (current == null) {
            return;
        }
        String channelId = config.getDiscordChatlogChannelId();
        TextChannel channel = resolveTextChannel(current, channelId, "Chatlog-Kanal");
        if (channel == null) {
            return;
        }

        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        String avatarUrl = buildAvatarUrl(targetUuid, targetName);

        int total = messages.size();
        StringBuilder preview = new StringBuilder();
        if (total == 0) {
            preview.append("Keine Chat-Nachrichten in den letzten 24 Stunden gefunden.");
        } else {
            int startIdx = Math.max(0, total - 12);
            preview.append("```txt\n");
            for (int i = startIdx; i < total; i++) {
                PunishmentRepository.ChatMessageRecord msg = messages.get(i);
                String ts = DurationUtil.formatTimestamp(msg.createdAt(), config.getZoneId());
                String safeMsg = msg.message().replace("```", "'''");
                String line = "[" + ts + "] [" + msg.serverName() + "] " + targetName + ": " + safeMsg + "\n";
                if (preview.length() + line.length() > 980) {
                    break;
                }
                preview.append(line);
            }
            preview.append("```");
            if (startIdx > 0) {
                preview.append("\n*Zeige die letzten ").append(total - startIdx).append(" von ").append(total).append(" Nachrichten. Vollständiger Verlauf im Anhang.*");
            }
        }

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(new Color(0x00BCD4))
                .setAuthor(brandName, null, iconUrl)
                .setTitle("Chatlog #" + snapshotId + " — " + targetName)
                .setDescription("Gespeicherter Chatverlauf der letzten 24 Stunden.")
                .addField("Spieler", targetName, true)
                .addField("Erstellt von", actorName, true)
                .addField("Nachrichten (24h)", String.valueOf(total), true)
                .addField("Vorschau", preview.toString(), false)
                .setFooter(footerText, iconUrl)
                .setTimestamp(Instant.now());

        if (avatarUrl != null) {
            eb.setThumbnail(avatarUrl);
        }

        if (total > 0) {
            StringBuilder transcript = new StringBuilder();
            transcript.append("SWLegende.de Chatlog #").append(snapshotId).append("\n");
            transcript.append("Spieler: ").append(targetName).append(" (").append(targetUuid).append(")\n");
            transcript.append("Erstellt von: ").append(actorName).append("\n");
            transcript.append("Zeitraum: Letzte 24 Stunden (").append(total).append(" Nachrichten)\n");
            transcript.append("====================================================================\n\n");
            for (PunishmentRepository.ChatMessageRecord msg : messages) {
                String ts = DurationUtil.formatTimestamp(msg.createdAt(), config.getZoneId());
                transcript.append("[").append(ts).append("] [").append(msg.serverName()).append("] ")
                        .append(targetName).append(": ").append(msg.message()).append("\n");
            }
            String safeFileName = "chatlog-" + targetName.replaceAll("[^a-zA-Z0-9_-]", "_") + "-" + snapshotId + ".txt";
            FileUpload upload = FileUpload.fromData(transcript.toString().getBytes(StandardCharsets.UTF_8), safeFileName);
            channel.sendMessageEmbeds(eb.build()).addFiles(upload).queue(
                    null,
                    err -> logger.warn("Konnte Chatlog #{} nicht in Kanal {} senden: {}", snapshotId, channelId, err.getMessage())
            );
        } else {
            channel.sendMessageEmbeds(eb.build()).queue(
                    null,
                    err -> logger.warn("Konnte Chatlog #{} nicht in Kanal {} senden: {}", snapshotId, channelId, err.getMessage())
            );
        }
    }

    // -------------------------------------------------------------------------
    // Report-System (Thread + Embed + Rollen-Pings unter dem Embed)
    // -------------------------------------------------------------------------

    public void logNewReport(PlayerReport report) {
        JDA current = this.jda;
        if (current == null || report == null) {
            return;
        }
        String channelId = config.getDiscordReportThreadsChannelId();
        TextChannel parent = resolveTextChannel(current, channelId, "Report-Thread-Kanal");
        if (parent == null) {
            return;
        }

        String rawThreadName = "Report-" + report.targetName() + "-" + report.id();
        final String threadName = rawThreadName.length() > 100 ? rawThreadName.substring(0, 100) : rawThreadName;

        MessageEmbed embed = buildReportEmbed(report, null);
        String pingContent = buildRolePingLine(config.getDiscordReportPingRoleIds());

        parent.createThreadChannel(threadName).queue(
                thread -> thread.sendMessageEmbeds(embed).queue(
                        embedMsg -> {
                            executor.execute(() -> {
                                try {
                                    repository.updateReportDiscordInfo(report.id(), thread.getId(), embedMsg.getId());
                                } catch (SQLException ex) {
                                    logger.warn("Konnte Discord-Thread/Message-ID für Report #{} nicht speichern: {}", report.id(), ex.getMessage());
                                }
                            });
                            // Rollen-Pings direkt unter dem Embed senden (exakt wie auf dem Referenz-Screenshot)
                            if (!pingContent.isEmpty()) {
                                thread.sendMessage(pingContent).queue(
                                        null,
                                        err -> logger.warn("Konnte Report-Rollen-Ping nicht in Thread {} senden: {}", thread.getId(), err.getMessage())
                                );
                            }
                        },
                        err -> logger.warn("Konnte Report-Embed nicht in Thread {} senden: {}", thread.getId(), err.getMessage())
                ),
                err -> logger.warn("Konnte Report-Thread '{}' in Kanal {} nicht erstellen: {}",
                        threadName, channelId, err.getMessage())
        );
    }

    public void updateReportStatus(PlayerReport report, String staffName) {
        JDA current = this.jda;
        if (current == null || report == null) {
            return;
        }
        String threadId = report.discordThreadId();
        if (threadId == null || threadId.isBlank()) {
            return;
        }
        ThreadChannel thread = current.getThreadChannelById(threadId);
        if (thread == null) {
            return;
        }

        MessageEmbed updatedEmbed = buildReportEmbed(report, staffName);
        Runnable performUpdate = () -> {
            if (report.discordMessageId() != null && !report.discordMessageId().isBlank()) {
                thread.editMessageEmbedsById(report.discordMessageId(), updatedEmbed).queue(
                        null,
                        err -> logger.warn("Konnte Report-Embed für Report #{} nicht aktualisieren: {}", report.id(), err.getMessage())
                );
            }
        };

        if (thread.isArchived()) {
            thread.getManager().setArchived(false).queue(v -> performUpdate.run(), err -> {});
        } else {
            performUpdate.run();
        }
    }

    private MessageEmbed buildReportEmbed(PlayerReport report, String staffOverride) {
        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        String avatarUrl = buildAvatarUrl(report.targetUuid(), report.targetName());

        String normalizedStatus = report.status() == null ? "OPEN" : report.status().toUpperCase();
        String staffName = (staffOverride != null && !staffOverride.isBlank()) ? staffOverride : report.claimedByName();
        String staffSuffix = (staffName != null && !staffName.isBlank()) ? " (von " + staffName + ")" : "";

        Color embedColor;
        String statusText;
        switch (normalizedStatus) {
            case "IN_PROGRESS" -> {
                embedColor = new Color(0xF59E0B);
                statusText = "\uD83D\uDFE1 In Bearbeitung" + staffSuffix;
            }
            case "ACCEPTED" -> {
                embedColor = new Color(0x22C55E);
                statusText = "\u2705 Angenommen" + staffSuffix;
            }
            case "DENIED" -> {
                embedColor = new Color(0xEF4444);
                statusText = "\u274C Abgelehnt" + staffSuffix;
            }
            default -> {
                embedColor = new Color(0xFF0000);
                statusText = "\uD83D\uDFE2 Offen";
            }
        }

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(embedColor)
                .setAuthor(brandName, null, iconUrl)
                .setTitle("Report - " + report.targetName())
                .setDescription("Alle Informationen über diesen Report")
                .addField("Spielername", report.targetName(), true)
                .addField("Ersteller", report.reporterName(), true)
                .addField("Grund", report.reason(), true)
                .addField("Servername", report.serverName(), true)
                .addField("Report-ID", "#" + report.id(), true)
                .addField("Status", statusText, true);

        if (report.isNameReport()) {
            String savedName = (report.evidenceName() != null && !report.evidenceName().isBlank())
                    ? report.evidenceName()
                    : report.targetName();
            eb.addField("\uD83C\uDFF7\uFE0F Gemeldeter Name (Zeitpunkt des Reports)", "`" + savedName + "`", false);
        }

        if (report.isSkinReport()) {
            String skinHash = report.skinTextureHash();
            String uuidNoDash = report.targetUuid() != null ? report.targetUuid().toString().replace("-", "") : "";
            String render3dUrl = (skinHash != null && !skinHash.isBlank())
                    ? "https://vzge.me/full/384/" + skinHash + ".png"
                    : (!uuidNoDash.isEmpty() ? "https://vzge.me/full/384/" + uuidNoDash + ".png" : null);
            String skinInfo = (report.evidenceSkinUrl() != null && !report.evidenceSkinUrl().isBlank())
                    ? "Aktueller Skin wurde gespeichert ([Skin-Textur](" + report.evidenceSkinUrl() + ")) — interaktives 3D-Modell im Team-Panel."
                    : "3D-Ansicht des gemeldeten Skins.";
            eb.addField("\uD83C\uDFA8 Gespeicherter Skin (3D-Ansicht)", skinInfo, false);
            if (render3dUrl != null) {
                eb.setImage(render3dUrl);
            }
        }

        eb.addField("Team-Dashboard", "[Report im Panel öffnen](https://swlegende.de/ea/staff)", false)
                .setFooter(footerText, iconUrl)
                .setTimestamp(Instant.ofEpochMilli(report.createdAt()));

        if (avatarUrl != null) {
            eb.setThumbnail(avatarUrl);
        }
        return eb.build();
    }

    private static String buildRolePingLine(List<String> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String roleId : roleIds) {
            String trimmed = roleId == null ? "" : roleId.trim();
            if (!trimmed.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append(" ");
                }
                sb.append("<@&").append(trimmed).append(">");
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Embed Builders (Exaktes Layout nach Screenshots 4 & 5)
    // -------------------------------------------------------------------------

    private MessageEmbed buildDetailedPunishmentEmbed(Punishment p) {
        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        String avatarUrl = buildAvatarUrl(p);

        String createdFormatted = DurationUtil.formatTimestamp(p.createdAt(), config.getZoneId());
        String expiresFormatted = p.isPermanent()
                ? "Permanent"
                : DurationUtil.formatTimestamp(p.expiresAt(), config.getZoneId());

        EmbedBuilder eb = new EmbedBuilder();
        eb.setAuthor(brandName, null, iconUrl);
        if (avatarUrl != null) {
            eb.setThumbnail(avatarUrl);
        }

        if (p.type() == PunishmentType.BAN) {
            eb.setColor(COLOR_BAN_EMBED);
            eb.setTitle("Ban");
            eb.setDescription("Alle Informationen über diesen Ban");
            eb.addField("Verbannt", p.targetName(), true);
            eb.addField("Verbannt von", p.actorName(), true);
            eb.addField("Grund", p.reason(), true);
            eb.addField("BanID", "#" + p.id(), true);
            eb.addField("Verbannt bis", expiresFormatted, true);
            eb.addField("Verbannt am", createdFormatted, true);
        } else {
            eb.setColor(COLOR_MUTE_EMBED);
            eb.setTitle("Mute");
            eb.setDescription("Alle Informationen über diesen Mute");
            eb.addField("Stummgeschaltet", p.targetName(), true);
            eb.addField("Stummgeschaltet von", p.actorName(), true);
            eb.addField("Grund", p.reason(), true);
            eb.addField("MuteID", "#" + p.id(), true);
            eb.addField("Stummgeschaltet bis", expiresFormatted, true);
            eb.addField("Stummgeschaltet am", createdFormatted, true);
        }

        eb.setFooter(footerText, iconUrl);
        eb.setTimestamp(Instant.ofEpochMilli(p.createdAt()));
        return eb.build();
    }

    private MessageEmbed buildRemovedThreadEmbed(Punishment p, String actorName, String removeReason) {
        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        boolean isBan = p.type() == PunishmentType.BAN;
        long now = System.currentTimeMillis();

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(COLOR_LOG_REMOVE)
                .setAuthor(brandName, null, iconUrl)
                .setTitle(isBan ? "Unban" : "Unmute")
                .setDescription(isBan ? "Dieser Ban wurde aufgehoben" : "Dieser Mute wurde aufgehoben")
                .addField("Spieler", p.targetName(), true)
                .addField("Aufgehoben von", actorName, true)
                .addField(isBan ? "BanID" : "MuteID", "#" + p.id(), true);

        if (removeReason != null && !removeReason.isBlank()) {
            eb.addField("Notiz", removeReason, false);
        }

        eb.setFooter(footerText, iconUrl);
        eb.setTimestamp(Instant.ofEpochMilli(now));
        return eb.build();
    }

    private MessageEmbed buildShortenedThreadEmbed(Punishment p, String actorName) {
        String brandName = config.getDiscordBrandName();
        String footerText = config.getDiscordFooterText();
        String iconUrl = nullableUrl(config.getDiscordBrandIconUrl());
        boolean isBan = p.type() == PunishmentType.BAN;
        long now = p.shortenedAt() != null ? p.shortenedAt() : System.currentTimeMillis();

        return new EmbedBuilder()
                .setColor(COLOR_LOG_SHORTEN)
                .setAuthor(brandName, null, iconUrl)
                .setTitle(isBan ? "Ban verkürzt" : "Mute verkürzt")
                .setDescription("Die Strafdauer wurde angepasst")
                .addField("Spieler", p.targetName(), true)
                .addField("Verkürzt von", actorName, true)
                .addField("Neuer Grund", p.reason(), true)
                .addField(isBan ? "BanID" : "MuteID", "#" + p.id(), true)
                .addField("Neue Dauer", DurationUtil.formatDuration(p.durationMillis()), true)
                .addField("Neu bis", DurationUtil.formatTimestamp(p.expiresAt(), config.getZoneId()), true)
                .setFooter(footerText, iconUrl)
                .setTimestamp(Instant.ofEpochMilli(now))
                .build();
    }

    private void postThreadUpdate(JDA current, String threadId, MessageEmbed embed, boolean archiveAfter) {
        if (threadId == null || threadId.isBlank()) {
            return;
        }
        ThreadChannel thread = current.getThreadChannelById(threadId);
        if (thread == null) {
            return;
        }
        Runnable send = () -> thread.sendMessageEmbeds(embed).queue(
                msg -> {
                    if (archiveAfter) {
                        thread.getManager().setArchived(true).queue(null, err -> {});
                    }
                },
                err -> logger.warn("Konnte Thread-Update nicht in Thread {} senden: {}", threadId, err.getMessage())
        );

        if (thread.isArchived()) {
            thread.getManager().setArchived(false).queue(v -> send.run(), err -> {});
        } else {
            send.run();
        }
    }

    private TextChannel resolveTextChannel(JDA current, String rawId, String label) {
        if (rawId == null || rawId.isBlank() || rawId.startsWith("DEINE_")) {
            return null;
        }
        try {
            TextChannel channel = current.getTextChannelById(rawId);
            if (channel == null) {
                logger.warn("Discord {} mit ID '{}' wurde nicht gefunden (Bot-Zugriff prüfen!).", label, rawId);
            }
            return channel;
        } catch (NumberFormatException ex) {
            logger.warn("Ungültige Discord Channel-ID '{}' für {}.", rawId, label);
            return null;
        }
    }

    private String buildThreadName(Punishment p) {
        String name = config.getDiscordThreadNameFormat()
                .replace("{player}", p.targetName())
                .replace("{timestamp}", String.valueOf(p.createdAt()))
                .replace("{id}", String.valueOf(p.id()))
                .replace("{type}", p.type().name().toLowerCase());
        // Discord Thread-Namen sind auf 100 Zeichen begrenzt
        return name.length() > 100 ? name.substring(0, 100) : name;
    }

    private String buildAvatarUrl(Punishment p) {
        return buildAvatarUrl(p.targetUuid(), p.targetName());
    }

    private String buildAvatarUrl(UUID uuid, String name) {
        String template = config.getDiscordAvatarUrlTemplate();
        if (template.isBlank() || uuid == null) {
            return null;
        }
        return template
                .replace("{uuid}", uuid.toString().replace("-", ""))
                .replace("{name}", name != null ? name : "");
    }

    private static String nullableUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        return null;
    }
}

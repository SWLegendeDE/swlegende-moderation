package de.swlegende.moderation.service;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.config.ReportReasonTemplate;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.model.PlayerProfile;
import de.swlegende.moderation.model.PlayerReport;
import de.swlegende.moderation.util.DurationUtil;
import de.swlegende.moderation.util.Permissions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import com.velocitypowered.api.util.GameProfile;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verwaltet das gesamte Report-System:
 * - Öffnen des Report-GUIs auf dem Backend-Server via Plugin-Messaging (swlegende:moderation)
 *   mit automatischem, farbigem Chat-Fallback (ohne weißen Text), falls der Backend-Server
 *   noch keinen GUI-Handler besitzt.
 * - Cooldown-, Bypass- & Duplikat-Prüfung.
 * - Speicherung in SQLite/MySQL (synchronisiert mit dem Staff-Web-Dashboard).
 * - Live-Team-Benachrichtigungen für Teammitglieder mit moderation.report.see.
 * - Discord-Thread, Embed & Rollen-Pings via DiscordBotService.
 */
public class ReportService {

    private static final long BACKEND_GUI_ACK_TIMEOUT_MS = 1500L;

    private final ProxyServer server;
    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final PlayerResolver playerResolver;
    private final MessageService messages;
    private final NotifyService notifyService;
    private final DiscordBotService discordBot;
    private final ExecutorService executor;
    private final Logger logger;

    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pendingGuiAcks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService guiFallbackScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "SWLegende-Report-GUI-Fallback");
        t.setDaemon(true);
        return t;
    });

    public ReportService(
            ProxyServer server,
            ConfigManager config,
            PunishmentRepository repository,
            PlayerResolver playerResolver,
            MessageService messages,
            NotifyService notifyService,
            DiscordBotService discordBot,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.repository = repository;
        this.playerResolver = playerResolver;
        this.messages = messages;
        this.notifyService = notifyService;
        this.discordBot = discordBot;
        this.executor = executor;
        this.logger = logger;
    }

    public void stop() {
        guiFallbackScheduler.shutdownNow();
    }

    public void evictPlayer(UUID uuid) {
        pendingGuiAcks.remove(uuid);
    }

    public Component reportPrefixed(String miniMessageBody) {
        return messages.parse(config.getReportPrefix() + miniMessageBody);
    }

    /**
     * Öffnet das Report-Auswahlfenster für den Spieler (Backend-GUI via Plugin-Message,
     * oder farbiges klickbares Chat-Menü als Fallback nach 350ms ohne Backend-ACK).
     */
    public void openReportMenuAsync(Player reporter, String targetInput) {
        if (!config.isReportEnabled()) {
            reporter.sendMessage(reportPrefixed("<red>Das Report-System ist derzeit deaktiviert."));
            return;
        }
        if (targetInput == null || targetInput.isBlank()) {
            reporter.sendMessage(reportPrefixed("<gray>Nutze: <aqua>/report <Spieler> <dark_gray>[<yellow>Grund<dark_gray>]"));
            return;
        }

        executor.execute(() -> {
            Optional<PlayerProfile> targetOpt = validateTargetAndLimits(reporter, targetInput);
            if (targetOpt.isEmpty()) {
                return;
            }
            PlayerProfile target = targetOpt.get();

            // Backend-Server via Plugin-Messaging bitten, das Report-Inventar-GUI zu öffnen
            boolean sentToBackend = sendOpenGuiPayload(reporter, target);
            if (!sentToBackend) {
                reporter.sendMessage(reportPrefixed("<red>Das Report-Menü konnte auf diesem Server nicht geöffnet werden."));
                return;
            }

            long requestToken = System.nanoTime();
            pendingGuiAcks.put(reporter.getUniqueId(), requestToken);
            guiFallbackScheduler.schedule(() -> {
                if (pendingGuiAcks.remove(reporter.getUniqueId(), requestToken)) {
                    server.getPlayer(reporter.getUniqueId()).ifPresent(p ->
                            p.sendMessage(reportPrefixed("<red>Das Report-Menü ist auf diesem Server derzeit nicht verfügbar."))
                    );
                }
            }, BACKEND_GUI_ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        });
    }

    /**
     * Bestätigt, dass der Backend-Server das Report-Inventar-GUI erfolgreich geöffnet hat.
     */
    public void acknowledgeBackendGui(UUID reporterUuid) {
        pendingGuiAcks.remove(reporterUuid);
    }

    /**
     * Verarbeitet eingehende Backend-Plugin-Messages auf swlegende:moderation für das Report-System.
     * Rückgabe: true, wenn die Nachricht zum Report-System gehört und verarbeitet wurde.
     */
    public boolean handleBackendPluginMessage(Player player, String payload) {
        if (payload == null || payload.isBlank()) {
            return false;
        }
        if (payload.equals("REPORT:ACK") || payload.startsWith("REPORT:ACK|")) {
            acknowledgeBackendGui(player.getUniqueId());
            return true;
        }
        if (payload.startsWith("REPORT:SUBMIT|")) {
            // Format: REPORT:SUBMIT|<targetUuid>|<targetName>|<reasonKey>
            String[] parts = payload.split("\\|", 4);
            if (parts.length >= 4) {
                String targetName = parts[2].trim();
                String reasonKey = parts[3].trim();
                submitReportAsync(player, targetName, reasonKey);
            }
            return true;
        }
        return false;
    }

    /**
     * Erstellt einen neuen Report gegen einen Spieler für einen konfigurierten Grund.
     */
    public void submitReportAsync(Player reporter, String targetInput, String reasonInput) {
        if (!config.isReportEnabled()) {
            reporter.sendMessage(reportPrefixed("<red>Das Report-System ist derzeit deaktiviert."));
            return;
        }

        Optional<ReportReasonTemplate> reasonOpt = config.findReportReason(reasonInput);
        if (reasonOpt.isEmpty()) {
            reporter.sendMessage(reportPrefixed("<red>Ungültiger Report-Grund <dark_gray>'<yellow>"
                    + MessageService.escapeMiniMessage(reasonInput) + "<dark_gray>'<red>."));
            sendReasonHint(reporter, targetInput);
            return;
        }
        ReportReasonTemplate reasonTemplate = reasonOpt.get();

        executor.execute(() -> {
            Optional<PlayerProfile> targetOpt = validateTargetAndLimits(reporter, targetInput);
            if (targetOpt.isEmpty()) {
                return;
            }
            PlayerProfile target = targetOpt.get();

            String serverName = resolveServerName(target.uuid(), reporter);
            long now = System.currentTimeMillis();

            String evidenceName = target.username();
            String evidenceSkinUrl = null;
            String evidenceSkinModel = null;
            String evidenceSkinPng = null;
            if (isSkinReason(reasonTemplate)) {
                SkinSnapshot snap = captureSkinSnapshot(target.uuid());
                if (snap != null) {
                    evidenceSkinUrl = snap.url();
                    evidenceSkinModel = snap.model();
                    evidenceSkinPng = snap.pngBase64();
                }
            }

            try {
                PlayerReport saved = repository.insertReport(
                        target.uuid(),
                        target.username(),
                        reporter.getUniqueId(),
                        reporter.getUsername(),
                        reasonTemplate.key(),
                        serverName,
                        now,
                        evidenceName,
                        evidenceSkinUrl,
                        evidenceSkinModel,
                        evidenceSkinPng
                );

                if (!Permissions.hasReportCooldownBypass(reporter)) {
                    cooldowns.put(reporter.getUniqueId(), now);
                }

                // Bestätigung an den meldenden Spieler (vollständig farbig, kein weißer Text)
                reporter.sendMessage(reportPrefixed(
                        "<green>Dein Report gegen <red>" + MessageService.escapeMiniMessage(target.username())
                                + " <dark_gray>(<" + safeColor(reasonTemplate.color()) + ">"
                                + MessageService.escapeMiniMessage(reasonTemplate.displayName())
                                + "<dark_gray>) <green>wurde erfolgreich gesendet <dark_gray>(<gray>#" + saved.id() + "<dark_gray>)<green>."
                ));

                // Live-Benachrichtigung an alle Teammitglieder mit moderation.report.see
                broadcastReportToStaff(saved, reasonTemplate);

                // Discord-Thread + Embed + Rollen-Pings erstellen
                discordBot.logNewReport(saved);
            } catch (SQLException ex) {
                logger.error("Fehler beim Speichern eines Reports von {} gegen {}", reporter.getUsername(), target.username(), ex);
                reporter.sendMessage(reportPrefixed("<red>Fehler beim Speichern deines Reports. Bitte versuche es später erneut."));
            }
        });
    }

    /**
     * Zeigt Teammitgliedern alle offenen und in Bearbeitung befindlichen Reports im Chat an.
     */
    public void listOpenReportsAsync(CommandSource source) {
        executor.execute(() -> {
            try {
                List<PlayerReport> openReports = repository.findOpenReports(15);
                source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
                source.sendMessage(reportPrefixed("<gold><bold>Offene Reports</bold> <dark_gray>(<yellow>" + openReports.size() + "<dark_gray>)"));
                if (openReports.isEmpty()) {
                    source.sendMessage(messages.parse("<gray>Aktuell gibt es <green>keine offenen Reports<gray>."));
                } else {
                    boolean canManage = Permissions.canManageReports(source);
                    for (PlayerReport r : openReports) {
                        String statusTag = r.isInProgress()
                                ? "<gold>[In Bearbeitung" + (r.claimedByName() != null ? ": " + MessageService.escapeMiniMessage(r.claimedByName()) : "") + "]"
                                : "<green>[Offen]";
                        String timeStr = DurationUtil.formatTimestamp(r.createdAt(), config.getZoneId());

                        Component line = messages.parse(
                                "<gray>↳ <dark_aqua>#" + r.id() + " " + statusTag
                                        + " <aqua>" + MessageService.escapeMiniMessage(r.reporterName())
                                        + " <gray>reported <red>" + MessageService.escapeMiniMessage(r.targetName())
                                        + " <gray>für <#FF6B6B>" + MessageService.escapeMiniMessage(r.reason())
                                        + " <dark_gray>[<yellow>" + MessageService.escapeMiniMessage(r.serverName()) + "<dark_gray>]"
                        ).hoverEvent(HoverEvent.showText(messages.parse(
                                "<gold><bold>Report #" + r.id() + "</bold>\n"
                                        + "<gray>Gemeldeter Spieler: <red>" + MessageService.escapeMiniMessage(r.targetName()) + "\n"
                                        + "<gray>Ersteller: <aqua>" + MessageService.escapeMiniMessage(r.reporterName()) + "\n"
                                        + "<gray>Grund: <#FF6B6B>" + MessageService.escapeMiniMessage(r.reason()) + "\n"
                                        + "<gray>Server: <yellow>" + MessageService.escapeMiniMessage(r.serverName()) + "\n"
                                        + "<gray>Zeitpunkt: <gray>" + timeStr
                        )));

                        if (canManage) {
                            Component acceptBtn = messages.parse(" <green>[✓ Annehmen]")
                                    .hoverEvent(HoverEvent.showText(messages.parse("<green>Klicke, um Report #" + r.id() + " anzunehmen")))
                                    .clickEvent(ClickEvent.runCommand("/reports accept " + r.id()));
                            Component denyBtn = messages.parse(" <red>[✕ Ablehnen]")
                                    .hoverEvent(HoverEvent.showText(messages.parse("<red>Klicke, um Report #" + r.id() + " abzulehnen")))
                                    .clickEvent(ClickEvent.runCommand("/reports deny " + r.id()));
                            line = line.append(acceptBtn).append(denyBtn);
                        }
                        source.sendMessage(line);
                    }
                }
                source.sendMessage(messages.parse("<gray>Team-Panel: <aqua><click:open_url:'https://swlegende.de/ea/staff'>swlegende.de/ea/staff</click>"));
                source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
            } catch (SQLException ex) {
                logger.error("Fehler beim Laden der offenen Reports", ex);
                source.sendMessage(reportPrefixed("<red>Fehler beim Laden der Reports."));
            }
        });
    }

    /**
     * Schließt einen Report ingame als ACCEPTED oder DENIED und aktualisiert Discord.
     */
    public void closeReportIngameAsync(CommandSource staff, long reportId, boolean accept, String note) {
        executor.execute(() -> {
            try {
                Optional<PlayerReport> opt = repository.findReportById(reportId);
                if (opt.isEmpty()) {
                    staff.sendMessage(reportPrefixed("<red>Report <yellow>#" + reportId + " <red>wurde nicht gefunden."));
                    return;
                }
                PlayerReport report = opt.get();
                if (report.isClosed()) {
                    staff.sendMessage(reportPrefixed("<yellow>Report <gold>#" + reportId + " <yellow>wurde bereits abgeschlossen."));
                    return;
                }

                String actorName = staff instanceof Player p ? p.getUsername() : ModerationService.CONSOLE_ACTOR_NAME;
                String newStatus = accept ? "ACCEPTED" : "DENIED";
                String decisionType = accept ? "ACCEPT" : "DENY";
                long now = System.currentTimeMillis();

                repository.updateReportStatusIngame(reportId, newStatus, actorName, decisionType, note, now);

                PlayerReport updated = new PlayerReport(
                        report.id(), report.targetUuid(), report.targetName(),
                        report.reporterUuid(), report.reporterName(),
                        report.reason(), report.serverName(), newStatus,
                        report.claimedById(), actorName, decisionType, note,
                        report.discordThreadId(), report.discordMessageId(),
                        report.createdAt(), now,
                        report.evidenceName(), report.evidenceSkinUrl(),
                        report.evidenceSkinModel(), report.evidenceSkinPng()
                );

                staff.sendMessage(reportPrefixed(
                        "<gray>Report <yellow>#" + reportId + " <gray>gegen <red>" + MessageService.escapeMiniMessage(report.targetName())
                                + " <gray>wurde als " + (accept ? "<green><bold>Angenommen</bold>" : "<red><bold>Abgelehnt</bold>")
                                + " <gray>markiert."
                ));

                // Meldenden Spieler informieren, falls online
                notifyReporterOfDecision(updated, accept);

                // Discord-Embed im Thread aktualisieren
                discordBot.updateReportStatus(updated, actorName);
            } catch (SQLException ex) {
                logger.error("Fehler beim Schließen von Report #{}", reportId, ex);
                staff.sendMessage(reportPrefixed("<red>Datenbankfehler beim Aktualisieren des Reports."));
            }
        });
    }

    public void notifyReporterOfDecision(PlayerReport report, boolean accepted) {
        server.getPlayer(report.reporterUuid()).ifPresent(reporter -> {
            if (accepted) {
                reporter.sendMessage(reportPrefixed(
                        "<green>Dein Report <dark_gray>(<gray>#" + report.id() + "<dark_gray>) <green>gegen <red>"
                                + MessageService.escapeMiniMessage(report.targetName())
                                + " <green>wurde <bold>bearbeitet</bold><green>. Vielen Dank für deine Hilfe!"
                ));
            } else {
                reporter.sendMessage(reportPrefixed(
                        "<gray>Dein Report <dark_gray>(<yellow>#" + report.id() + "<dark_gray>) <gray>gegen <red>"
                                + MessageService.escapeMiniMessage(report.targetName())
                                + " <gray>wurde überprüft und <red>abgelehnt<gray>."
                ));
            }
        });
    }

    // -------------------------------------------------------------------------
    // Interne Hilfsmethoden
    // -------------------------------------------------------------------------

    private Optional<PlayerProfile> validateTargetAndLimits(Player reporter, String targetInput) {
        Optional<Player> onlineTarget = server.getPlayer(targetInput);
        PlayerProfile targetProfile;

        if (onlineTarget.isPresent()) {
            Player targetPlayer = onlineTarget.get();
            if (targetPlayer.getUniqueId().equals(reporter.getUniqueId())) {
                reporter.sendMessage(reportPrefixed("<red>Du kannst dich nicht selbst melden."));
                return Optional.empty();
            }
            if (Permissions.hasReportBypass(targetPlayer)) {
                reporter.sendMessage(reportPrefixed("<red>Dieser Spieler kann nicht gemeldet werden."));
                return Optional.empty();
            }
            targetProfile = new PlayerProfile(targetPlayer.getUniqueId(), targetPlayer.getUsername());
        } else {
            Optional<PlayerProfile> resolved = playerResolver.resolve(targetInput);
            if (resolved.isEmpty()) {
                reporter.sendMessage(reportPrefixed("<red>Der Spieler <yellow>"
                        + MessageService.escapeMiniMessage(targetInput) + " <red>wurde nicht gefunden."));
                return Optional.empty();
            }
            targetProfile = resolved.get();
            if (targetProfile.uuid().equals(reporter.getUniqueId())) {
                reporter.sendMessage(reportPrefixed("<red>Du kannst dich nicht selbst melden."));
                return Optional.empty();
            }
        }

        // Cooldown prüfen
        int cooldownSec = config.getReportCooldownSeconds();
        if (cooldownSec > 0 && !Permissions.hasReportCooldownBypass(reporter)) {
            Long last = cooldowns.get(reporter.getUniqueId());
            if (last != null) {
                long elapsedMs = System.currentTimeMillis() - last;
                long remainingMs = (cooldownSec * 1000L) - elapsedMs;
                if (remainingMs > 0) {
                    long secLeft = (remainingMs + 999L) / 1000L;
                    reporter.sendMessage(reportPrefixed(
                            "<red>Bitte warte noch <yellow>" + secLeft + " Sekunden<red>, bevor du erneut jemanden meldest."
                    ));
                    return Optional.empty();
                }
            }
        }

        // Doppelten offenen Report verhindern
        try {
            if (repository.hasOpenReport(reporter.getUniqueId(), targetProfile.uuid())) {
                reporter.sendMessage(reportPrefixed(
                        "<yellow>Du hast <red>" + MessageService.escapeMiniMessage(targetProfile.username())
                                + " <yellow>bereits gemeldet. Dein Report wird bereits geprüft!"
                ));
                return Optional.empty();
            }
        } catch (SQLException ex) {
            logger.warn("Konnte offenen Report-Check nicht ausführen: {}", ex.getMessage());
        }

        return Optional.of(targetProfile);
    }

    private boolean sendOpenGuiPayload(Player reporter, PlayerProfile target) {
        return reporter.getCurrentServer().map(conn -> {
            try {
                String title = config.getReportGuiTitle().replace("{target}", target.username());
                StringBuilder reasonsEncoded = new StringBuilder();
                for (ReportReasonTemplate r : config.getReportReasons().values()) {
                    if (!reasonsEncoded.isEmpty()) {
                        reasonsEncoded.append(";;");
                    }
                    reasonsEncoded.append(r.id()).append('~')
                            .append(sanitizePayloadField(r.key())).append('~')
                            .append(sanitizePayloadField(r.displayName())).append('~')
                            .append(sanitizePayloadField(r.material())).append('~')
                            .append(r.slot()).append('~')
                            .append(sanitizePayloadField(r.color())).append('~')
                            .append(sanitizePayloadField(r.description()));
                }
                String payload = "REPORT:OPEN|"
                        + target.uuid() + "|"
                        + sanitizePayloadField(target.username()) + "|"
                        + sanitizePayloadField(title) + "|"
                        + reasonsEncoded;
                conn.sendPluginMessage(ModerationService.MUTE_SYNC_CHANNEL, payload.getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (Exception ex) {
                logger.debug("Konnte REPORT:OPEN nicht an Backend senden: {}", ex.getMessage());
                return false;
            }
        }).orElse(false);
    }

    private void sendClickableReasonMenu(Player reporter, PlayerProfile target) {
        reporter.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
        reporter.sendMessage(reportPrefixed("<gray>Wähle einen Grund für <red><bold>"
                + MessageService.escapeMiniMessage(target.username()) + "</bold><gray>:"));
        for (ReportReasonTemplate r : config.getReportReasons().values()) {
            String colorTag = "<" + safeColor(r.color()) + ">";
            Component entry = messages.parse(
                    "<gray>↳ <dark_aqua>" + r.id() + " <dark_gray>» " + colorTag + "<bold>"
                            + MessageService.escapeMiniMessage(r.displayName()) + "</bold> <dark_gray>[<yellow>"
                            + MessageService.escapeMiniMessage(r.key()) + "<dark_gray>]"
            ).hoverEvent(HoverEvent.showText(messages.parse(
                    colorTag + "<bold>" + MessageService.escapeMiniMessage(r.displayName()) + "</bold>\n"
                            + (r.description().isBlank() ? "" : "<gray>" + MessageService.escapeMiniMessage(r.description()) + "\n")
                            + "<green>Klicke, um <red>" + MessageService.escapeMiniMessage(target.username())
                            + " <green>für <yellow>" + MessageService.escapeMiniMessage(r.key()) + " <green>zu melden!"
            ))).clickEvent(ClickEvent.runCommand("/report " + target.username() + " " + r.key()));
            reporter.sendMessage(entry);
        }
        reporter.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
    }

    private void sendReasonHint(Player reporter, String targetName) {
        StringBuilder sb = new StringBuilder("<gray>Verfügbare Gründe: ");
        boolean first = true;
        for (ReportReasonTemplate r : config.getReportReasons().values()) {
            if (!first) {
                sb.append("<dark_gray>, ");
            }
            sb.append("<yellow>").append(MessageService.escapeMiniMessage(r.key()));
            first = false;
        }
        reporter.sendMessage(reportPrefixed(sb.toString()));
        reporter.sendMessage(reportPrefixed("<gray>Oder nutze <aqua>/report "
                + MessageService.escapeMiniMessage(targetName) + " <gray>für das Auswahlmenü."));
    }

    private void broadcastReportToStaff(PlayerReport report, ReportReasonTemplate template) {
        String raw = config.getNotifyMessage(
                "report",
                "{prefix}<aqua>{reporter} <gray>reported <red>{target} <gray>für <#FF6B6B>{reason} <dark_gray>[<yellow>{server}<dark_gray>, <gray>#{id}<dark_gray>]"
        );
        String resolved = raw
                .replace("{prefix}", config.getReportPrefix())
                .replace("{reporter}", MessageService.escapeMiniMessage(report.reporterName()))
                .replace("{target}", MessageService.escapeMiniMessage(report.targetName()))
                .replace("{reason}", MessageService.escapeMiniMessage(report.reason()))
                .replace("{reason_name}", MessageService.escapeMiniMessage(template.displayName()))
                .replace("{server}", MessageService.escapeMiniMessage(report.serverName()))
                .replace("{id}", String.valueOf(report.id()));

        Component msg = messages.parse(resolved)
                .hoverEvent(HoverEvent.showText(messages.parse(
                        "<gold><bold>Neuer Report #" + report.id() + "</bold>\n"
                                + "<gray>Gemeldeter Spieler: <red>" + MessageService.escapeMiniMessage(report.targetName()) + "\n"
                                + "<gray>Ersteller: <aqua>" + MessageService.escapeMiniMessage(report.reporterName()) + "\n"
                                + "<gray>Grund: <#FF6B6B>" + MessageService.escapeMiniMessage(report.reason())
                                + " <dark_gray>(<gray>" + MessageService.escapeMiniMessage(template.displayName()) + "<dark_gray>)\n"
                                + "<gray>Server: <yellow>" + MessageService.escapeMiniMessage(report.serverName()) + "\n"
                                + "<green>Klicke, um <aqua>/reports <green>zu öffnen!"
                )))
                .clickEvent(ClickEvent.runCommand("/reports"));

        server.getConsoleCommandSource().sendMessage(msg);
        for (Player staff : server.getAllPlayers()) {
            if (Permissions.canSeeReports(staff) && notifyService.isNotifyEnabled(staff.getUniqueId())) {
                staff.sendMessage(msg);
            }
        }
    }

    private String resolveServerName(UUID targetUuid, Player reporter) {
        Optional<Player> targetOnline = server.getPlayer(targetUuid);
        if (targetOnline.isPresent()) {
            Optional<String> targetServer = targetOnline.get().getCurrentServer()
                    .map(conn -> conn.getServerInfo().getName());
            if (targetServer.isPresent()) {
                return targetServer.get();
            }
        }
        return reporter.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse("Netzwerk");
    }

    private static String sanitizePayloadField(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", " ").replace("~", "-").replace(";;", ";").replace("\n", " ");
    }

    private static String safeColor(String color) {
        if (color == null || color.isBlank()) {
            return "#FF5555";
        }
        String trimmed = color.trim();
        if (trimmed.equalsIgnoreCase("white") || trimmed.equalsIgnoreCase("#ffffff")) {
            return "#FF5555";
        }
        return trimmed;
    }

    private record SkinSnapshot(String url, String model, String pngBase64) {
    }

    private static final HttpClient SKIN_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final Pattern TEXTURES_VALUE_PATTERN = Pattern.compile("\"value\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SKIN_URL_PATTERN = Pattern.compile("\"SKIN\"\\s*:\\s*\\{[^}]*\"url\"\\s*:\\s*\"(https?://[^\"]+)\"");
    private static final Pattern SLIM_MODEL_PATTERN = Pattern.compile("\"model\"\\s*:\\s*\"slim\"");

    private static boolean isSkinReason(ReportReasonTemplate template) {
        if (template == null) {
            return false;
        }
        String key = template.key() != null ? template.key().toLowerCase(Locale.ROOT) : "";
        String name = template.displayName() != null ? template.displayName().toLowerCase(Locale.ROOT) : "";
        return key.contains("skin") || name.contains("skin");
    }

    /**
     * Lädt den aktuellen Minecraft-Skin des gemeldeten Spielers (zuerst aus dem Online-GameProfile,
     * sonst über die Mojang Session-API) und speichert die heruntergeladene PNG-Datei als Base64.
     */
    private SkinSnapshot captureSkinSnapshot(UUID targetUuid) {
        try {
            String texturesBase64 = null;
            Optional<Player> onlineTarget = server.getPlayer(targetUuid);
            if (onlineTarget.isPresent()) {
                for (GameProfile.Property prop : onlineTarget.get().getGameProfileProperties()) {
                    if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                        texturesBase64 = prop.getValue();
                        break;
                    }
                }
            }

            if (texturesBase64 == null) {
                String uuidNoDash = targetUuid.toString().replace("-", "");
                HttpRequest profileReq = HttpRequest.newBuilder(
                                URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + uuidNoDash))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
                HttpResponse<String> profileResp = SKIN_HTTP.send(profileReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (profileResp.statusCode() == 200 && profileResp.body() != null) {
                    Matcher m = TEXTURES_VALUE_PATTERN.matcher(profileResp.body());
                    if (m.find()) {
                        texturesBase64 = m.group(1);
                    }
                }
            }

            if (texturesBase64 == null || texturesBase64.isBlank()) {
                return null;
            }

            String decodedJson = new String(Base64.getDecoder().decode(texturesBase64), StandardCharsets.UTF_8);
            Matcher urlMatcher = SKIN_URL_PATTERN.matcher(decodedJson);
            if (!urlMatcher.find()) {
                return null;
            }
            String skinUrl = urlMatcher.group(1).replace("http://", "https://");
            String model = SLIM_MODEL_PATTERN.matcher(decodedJson).find() ? "slim" : "classic";

            String pngBase64 = null;
            HttpRequest pngReq = HttpRequest.newBuilder(URI.create(skinUrl))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<byte[]> pngResp = SKIN_HTTP.send(pngReq, HttpResponse.BodyHandlers.ofByteArray());
            if (pngResp.statusCode() == 200 && pngResp.body() != null && pngResp.body().length > 0) {
                pngBase64 = Base64.getEncoder().encodeToString(pngResp.body());
            }

            logger.info("Skin-Beweis für {} gespeichert (model={}, pngBytes={})",
                    targetUuid, model, pngBase64 != null ? pngBase64.length() : 0);
            return new SkinSnapshot(skinUrl, model, pngBase64);
        } catch (Exception ex) {
            logger.warn("Konnte Skin-Beweis für {} nicht herunterladen: {}", targetUuid, ex.getMessage());
            return null;
        }
    }
}

package de.swlegende.moderation.listener;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.service.NickService;
import de.swlegende.moderation.service.NotifyService;
import de.swlegende.moderation.service.PlayerStatsService;
import de.swlegende.moderation.service.ReportService;
import de.swlegende.moderation.util.Permissions;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Velocity Event-Listener zur Durchsetzung von Bans beim Join, Mutes im Chat & bei Chat-Befehlen
 * sowie dem verpflichtenden Server-Resourcepack, Nick-Sync und Report-GUI-Sync.
 */
public class ModerationListener {

    private final ProxyServer server;
    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final ModerationService moderationService;
    private final MessageService messages;
    private final NotifyService notifyService;
    private final PlayerStatsService playerStatsService;
    private final NickService nickService;
    private final ReportService reportService;
    private final ExecutorService executor;
    private final Logger logger;
    private final Set<UUID> packOfferedPlayers = ConcurrentHashMap.newKeySet();

    public ModerationListener(
            ProxyServer server,
            ConfigManager config,
            PunishmentRepository repository,
            ModerationService moderationService,
            MessageService messages,
            NotifyService notifyService,
            PlayerStatsService playerStatsService,
            NickService nickService,
            ReportService reportService,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.repository = repository;
        this.moderationService = moderationService;
        this.messages = messages;
        this.notifyService = notifyService;
        this.playerStatsService = playerStatsService;
        this.nickService = nickService;
        this.reportService = reportService;
        this.executor = executor;
        this.logger = logger;
    }

    /**
     * Prüft asynchron beim Login, ob ein aktiver Ban vorliegt.
     */
    @Subscribe(order = PostOrder.FIRST)
    public EventTask onLogin(LoginEvent event) {
        Player player = event.getPlayer();
        return EventTask.async(() -> {
            try {
                Optional<Punishment> activeBan = moderationService.checkActiveBan(player.getUniqueId());
                if (activeBan.isPresent()) {
                    long now = System.currentTimeMillis();
                    String verifyCode = null;
                    try {
                        verifyCode = repository.createOrRefreshVerifyCode(
                                player.getUniqueId(), player.getUsername(), 15L * 60_000L
                        );
                    } catch (SQLException ignored) {
                    }
                    event.setResult(ResultedEvent.ComponentResult.denied(
                            messages.buildBanScreen(activeBan.get(), now, verifyCode)
                    ));
                }
            } catch (SQLException ex) {
                logger.error("Fehler bei Ban-Prüfung beim Login für {} ({})", player.getUsername(), player.getUniqueId(), ex);
            }
        });
    }

    /**
     * Aktualisiert das Spielerprofil in der DB und lädt aktiven Mute + Notify-Einstellung in den Cache.
     */
    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        Player player = event.getPlayer();
        String ip = extractIp(player.getRemoteAddress());
        long now = System.currentTimeMillis();

        executor.execute(() -> {
            try {
                repository.upsertPlayer(player.getUniqueId(), player.getUsername(), ip, now);
            } catch (SQLException ex) {
                logger.error("Fehler beim Speichern des Spielerprofils für {}", player.getUsername(), ex);
            }
        });

        moderationService.loadActiveMuteAsync(player.getUniqueId());
        playerStatsService.onPlayerJoin(player);
        if (Permissions.has(player, Permissions.NOTIFY)) {
            notifyService.loadSettingAsync(player.getUniqueId());
        }
    }

    /**
     * Synchronisiert den aktuellen Mute-Status an den Backend-Server, sobald der Spieler verbunden ist.
     */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        moderationService.clearBuildMode(player.getUniqueId());
        moderationService.syncCurrentMuteStateToBackend(player);
        playerStatsService.onPlayerServerConnect(player);
        nickService.syncNickStateToBackend(player);

        if (config.isResourcePackEnabled() && packOfferedPlayers.add(player.getUniqueId())) {
            String urlTemplate = config.getResourcePackUrlTemplate();
            String sha1Hex = config.getResourcePackSha1();
            if (!urlTemplate.isBlank() && sha1Hex.length() == 40) {
                String ip = extractIp(player.getRemoteAddress());
                executor.execute(() -> {
                    try {
                        String token = repository.createPackToken(player.getUniqueId(), player.getUsername(), ip, 45_000L);
                        String url = urlTemplate.replace("{token}", token);
                        UUID packUuid = UUID.fromString(config.getResourcePackUuid());
                        ResourcePackInfo packInfo = server.createResourcePackBuilder(url)
                                .setId(packUuid)
                                .setHash(hexToBytes(sha1Hex))
                                .setShouldForce(config.isResourcePackRequired())
                                .setPrompt(messages.parse(config.getResourcePackPrompt()))
                                .build();
                        if (player.isActive()) {
                            player.sendResourcePackOffer(packInfo);
                        }
                    } catch (Exception ex) {
                        logger.error("Fehler beim Senden des Server-Resourcepacks an {}", player.getUsername(), ex);
                    }
                });
            }
        }
    }

    @Subscribe
    public void onResourcePackStatus(PlayerResourcePackStatusEvent event) {
        if (!config.isResourcePackEnabled()) {
            return;
        }
        PlayerResourcePackStatusEvent.Status status = event.getStatus();
        Player player = event.getPlayer();
        if (status == PlayerResourcePackStatusEvent.Status.DECLINED && config.isResourcePackRequired()) {
            player.disconnect(messages.parse(
                    "<dark_gray><strikethrough>                                        </strikethrough>\n"
                            + "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>\n\n"
                            + "<#FF6B6B>Du musst das Server-Texturepack akzeptieren, um hier zu spielen.\n\n"
                            + "<gray>Stelle in deiner Minecraft-Serverliste unter <yellow>Bearbeiten\n"
                            + "<gray>die Option <yellow>Server-Ressourcenpakete<gray> auf <green>Aktiviert<gray> oder <yellow>Nachfragen<gray>.\n"
                            + "<dark_gray><strikethrough>                                        </strikethrough>"
            ));
        } else if (status == PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD
                || status == PlayerResourcePackStatusEvent.Status.INVALID_URL
                || status == PlayerResourcePackStatusEvent.Status.DISCARDED) {
            logger.warn("ResourcePack-Status {} für {} — Spieler bleibt verbunden.", status, player.getUsername());
            player.sendMessage(messages.parse(
                    "<dark_gray>» <yellow>Hinweis: <gray>Das Server-Texturepack konnte gerade nicht geladen werden (<#FF6B6B>"
                            + status.name() + "<gray>). Rejoine bei Bedarf kurz."
            ));
        }
    }

    /**
     * Blockiert Chat-Nachrichten für aktiv gemutete Spieler und zeigt die Mute-Meldung.
     * Auf MC 1.19.1+ darf Velocity signierte Chat-Nachrichten nicht direkt abbrechen (sonst Protocol-State-Kick),
     * daher wird der Mute-Status per Plugin-Message an den Backend-Server synchronisiert und dort sauber gecancelt.
     */
    @Subscribe(order = PostOrder.FIRST)
    public void onPlayerChat(PlayerChatEvent event) {
        Player player = event.getPlayer();
        Optional<Punishment> activeMute = moderationService.getCachedActiveMute(player.getUniqueId());
        if (activeMute.isEmpty()) {
            String message = event.getMessage();
            if (message != null && !message.isBlank()) {
                String serverName = player.getCurrentServer()
                        .map(conn -> conn.getServerInfo().getName())
                        .orElse("Lobby");
                long now = System.currentTimeMillis();
                String trimmed = message.length() > 512 ? message.substring(0, 512) : message;
                executor.execute(() -> {
                    try {
                        repository.insertChatMessage(player.getUniqueId(), player.getUsername(), serverName, trimmed, now);
                    } catch (SQLException ex) {
                        logger.warn("Fehler beim Speichern der Chat-Nachricht von {}: {}", player.getUsername(), ex.getMessage());
                    }
                });
            }
            return;
        }

        if (player.getProtocolVersion().compareTo(ProtocolVersion.MINECRAFT_1_19_1) < 0) {
            event.setResult(PlayerChatEvent.ChatResult.denied());
        } else {
            moderationService.syncMuteToBackend(player, activeMute.get());
        }
        player.sendMessage(messages.buildMuteMessage(activeMute.get(), System.currentTimeMillis()));
    }

    /**
     * Blockiert konfigurierte Chat-Befehle (/msg, /tell, /r, /me, ...) für aktiv gemutete Spieler.
     */
    @Subscribe(order = PostOrder.FIRST)
    public void onCommandExecute(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof Player player)) {
            return;
        }
        Optional<Punishment> activeMute = moderationService.getCachedActiveMute(player.getUniqueId());
        if (activeMute.isEmpty()) {
            return;
        }

        String rawCommand = event.getCommand().trim();
        if (rawCommand.isEmpty()) {
            return;
        }
        String label = rawCommand.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (label.startsWith("/")) {
            label = label.substring(1);
        }
        // Namespace entfernen (z.B. minecraft:msg -> msg)
        int colonIdx = label.indexOf(':');
        if (colonIdx >= 0 && colonIdx < label.length() - 1) {
            label = label.substring(colonIdx + 1);
        }

        if (config.getBlockedMuteCommands().contains(label)) {
            event.setResult(CommandExecuteEvent.CommandResult.denied());
            player.sendMessage(messages.buildMuteMessage(activeMute.get(), System.currentTimeMillis()));
        }
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!ModerationService.MUTE_SYNC_CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        if (!(event.getSource() instanceof ServerConnection) || !(event.getTarget() instanceof Player player)) {
            return;
        }
        String payload = new String(event.getData(), StandardCharsets.UTF_8).trim();
        if ("NICK:TOGGLE".equals(payload)) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            if (!Permissions.canUseNick(player)) {
                player.sendMessage(messages.noPermission());
                return;
            }
            nickService.toggleNickAsync(player);
            return;
        }
        if (reportService != null && reportService.handleBackendPluginMessage(player, payload)) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        packOfferedPlayers.remove(uuid);
        playerStatsService.onPlayerDisconnect(event.getPlayer());
        moderationService.evictPlayer(uuid);
        notifyService.evict(uuid);
        nickService.evict(uuid);
        if (reportService != null) {
            reportService.evictPlayer(uuid);
        }
    }

    private static String extractIp(InetSocketAddress address) {
        if (address == null || address.getAddress() == null) {
            return null;
        }
        return address.getAddress().getHostAddress();
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }
}

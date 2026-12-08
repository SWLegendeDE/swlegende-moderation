package de.swlegende.moderation.listener;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.service.NotifyService;
import de.swlegende.moderation.util.Permissions;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/**
 * Velocity Event-Listener zur Durchsetzung von Bans beim Join und Mutes im Chat & bei Chat-Befehlen.
 */
public class ModerationListener {

    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final ModerationService moderationService;
    private final MessageService messages;
    private final NotifyService notifyService;
    private final ExecutorService executor;
    private final Logger logger;

    public ModerationListener(
            ConfigManager config,
            PunishmentRepository repository,
            ModerationService moderationService,
            MessageService messages,
            NotifyService notifyService,
            ExecutorService executor,
            Logger logger
    ) {
        this.config = config;
        this.repository = repository;
        this.moderationService = moderationService;
        this.messages = messages;
        this.notifyService = notifyService;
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
        if (Permissions.has(player, Permissions.NOTIFY)) {
            notifyService.loadSettingAsync(player.getUniqueId());
        }
    }

    /**
     * Synchronisiert den aktuellen Mute-Status an den Backend-Server, sobald der Spieler verbunden ist.
     */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        moderationService.clearBuildMode(event.getPlayer().getUniqueId());
        moderationService.syncCurrentMuteStateToBackend(event.getPlayer());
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
    public void onDisconnect(DisconnectEvent event) {
        moderationService.evictPlayer(event.getPlayer().getUniqueId());
        notifyService.evict(event.getPlayer().getUniqueId());
    }

    private static String extractIp(InetSocketAddress address) {
        if (address == null || address.getAddress() == null) {
            return null;
        }
        return address.getAddress().getHostAddress();
    }
}

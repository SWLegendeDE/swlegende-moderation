package de.swlegende.moderation.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.util.Permissions;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Verwaltet den /notify on|off Status pro Teammitglied und sendet Live-Moderationsmeldungen.
 */
public class NotifyService {

    private final ProxyServer server;
    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final MessageService messages;
    private final ExecutorService executor;
    private final Logger logger;

    private final Map<UUID, Boolean> cache = new ConcurrentHashMap<>();

    public NotifyService(
            ProxyServer server,
            ConfigManager config,
            PunishmentRepository repository,
            MessageService messages,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.repository = repository;
        this.messages = messages;
        this.executor = executor;
        this.logger = logger;
    }

    public void loadSettingAsync(UUID uuid) {
        executor.execute(() -> {
            try {
                Optional<Boolean> saved = repository.getNotifySetting(uuid);
                cache.put(uuid, saved.orElse(config.isDefaultNotifyEnabled()));
            } catch (SQLException ex) {
                logger.error("Fehler beim Laden der Notify-Einstellung für {}", uuid, ex);
            }
        });
    }

    public void evict(UUID uuid) {
        cache.remove(uuid);
    }

    public boolean isNotifyEnabled(UUID uuid) {
        return cache.getOrDefault(uuid, config.isDefaultNotifyEnabled());
    }

    public void setNotifyEnabled(UUID uuid, boolean enabled) {
        cache.put(uuid, enabled);
        executor.execute(() -> {
            try {
                repository.setNotifySetting(uuid, enabled);
            } catch (SQLException ex) {
                logger.error("Fehler beim Speichern der Notify-Einstellung für {}", uuid, ex);
            }
        });
    }

    public void notifyBan(Punishment punishment) {
        Component msg = messages.buildNotifyMessage(
                "ban",
                "{prefix}<aqua>{actor} <gray>hat <red>{target} <gray>gebannt <dark_gray>[<#FF6B6B>{reason}<dark_gray>, <yellow>{duration}<dark_gray>, <gray>#{id}<dark_gray>]",
                punishment,
                punishment.actorName()
        );
        broadcast(msg);
    }

    public void notifyMute(Punishment punishment) {
        Component msg = messages.buildNotifyMessage(
                "mute",
                "{prefix}<aqua>{actor} <gray>hat <red>{target} <gray>gemutet <dark_gray>[<#FF6B6B>{reason}<dark_gray>, <yellow>{duration}<dark_gray>, <gray>#{id}<dark_gray>]",
                punishment,
                punishment.actorName()
        );
        broadcast(msg);
    }

    public void notifyKick(String targetName, String actorName, String reason) {
        broadcast(messages.buildKickNotifyMessage(targetName, actorName, reason));
    }

    public void notifyUnban(Punishment punishment, String actorName) {
        Component msg = messages.buildNotifyMessage(
                "unban",
                "{prefix}<aqua>{actor} <gray>hat <green>{target} <gray>entbannt <dark_gray>(<gray>#{id}<dark_gray>)",
                punishment,
                actorName
        );
        broadcast(msg);
    }

    public void notifyUnmute(Punishment punishment, String actorName) {
        Component msg = messages.buildNotifyMessage(
                "unmute",
                "{prefix}<aqua>{actor} <gray>hat <green>{target} <gray>entmutet <dark_gray>(<gray>#{id}<dark_gray>)",
                punishment,
                actorName
        );
        broadcast(msg);
    }

    public void notifyShortenBan(Punishment punishment, String actorName) {
        Component msg = messages.buildNotifyMessage(
                "shorten-ban",
                "{prefix}<aqua>{actor} <gray>hat den Ban von <yellow>{target} <gray>verkürzt <dark_gray>[<#FF6B6B>{reason}<dark_gray>, <yellow>{duration}<dark_gray>, <gray>#{id}<dark_gray>]",
                punishment,
                actorName
        );
        broadcast(msg);
    }

    public void notifyShortenMute(Punishment punishment, String actorName) {
        Component msg = messages.buildNotifyMessage(
                "shorten-mute",
                "{prefix}<aqua>{actor} <gray>hat den Mute von <yellow>{target} <gray>verkürzt <dark_gray>[<#FF6B6B>{reason}<dark_gray>, <yellow>{duration}<dark_gray>, <gray>#{id}<dark_gray>]",
                punishment,
                actorName
        );
        broadcast(msg);
    }

    private void broadcast(Component message) {
        server.getConsoleCommandSource().sendMessage(message);
        for (Player player : server.getAllPlayers()) {
            if (Permissions.has(player, Permissions.NOTIFY) && isNotifyEnabled(player.getUniqueId())) {
                player.sendMessage(message);
            }
        }
    }
}

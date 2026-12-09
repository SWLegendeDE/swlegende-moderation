package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.service.PlayerStatsService;
import de.swlegende.moderation.util.Permissions;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * /scoreboard reload (Aliase: /sb reload, /swscoreboard reload)
 * Lädt die SWLegendeScoreboard config.yml sofort live neu und aktualisiert alle Scoreboards.
 */
public class ScoreboardCommand implements SimpleCommand {

    private static final String BRAND_PREFIX =
            "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final ProxyServer server;
    private final PlayerStatsService statsService;
    private final MessageService messages;

    public ScoreboardCommand(ProxyServer server, PlayerStatsService statsService, MessageService messages) {
        this.server = server;
        this.statsService = statsService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.canReloadScoreboard(source)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1 || !args[0].equalsIgnoreCase("reload")) {
            source.sendMessage(messages.parse(BRAND_PREFIX + "<gray>Verwendung: <yellow>/scoreboard reload"));
            return;
        }

        byte[] payload = "SCOREBOARD:RELOAD".getBytes(StandardCharsets.UTF_8);
        Set<String> sentServers = new HashSet<>();

        // Falls der Ausführende selbst auf einem Server ist, zuerst direkt darüber senden
        if (source instanceof Player staffPlayer) {
            staffPlayer.getCurrentServer().ifPresent(conn -> {
                if (sentServers.add(conn.getServerInfo().getName())) {
                    conn.sendPluginMessage(ModerationService.MUTE_SYNC_CHANNEL, payload);
                }
            });
        }

        // Auch an alle weiteren Backend-Server senden, auf denen Spieler verbunden sind
        for (Player online : server.getAllPlayers()) {
            online.getCurrentServer().ifPresent(conn -> {
                if (sentServers.add(conn.getServerInfo().getName())) {
                    conn.sendPluginMessage(ModerationService.MUTE_SYNC_CHANNEL, payload);
                }
            });
        }

        statsService.syncNowAsync();

        if (sentServers.isEmpty()) {
            source.sendMessage(messages.parse(
                    BRAND_PREFIX + "<yellow>Aktuell ist kein Spieler auf einem Backend-Server online. Die config.yml wird beim nächsten Join geladen."
            ));
        } else {
            source.sendMessage(messages.parse(
                    BRAND_PREFIX + "<green>Das Scoreboard wurde erfolgreich neu geladen und live aktualisiert!"
            ));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.canReloadScoreboard(invocation.source())) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            if ("reload".startsWith(prefix)) {
                return List.of("reload");
            }
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.canReloadScoreboard(invocation.source());
    }
}

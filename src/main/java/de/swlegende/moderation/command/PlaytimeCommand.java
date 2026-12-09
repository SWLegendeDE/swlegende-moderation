package de.swlegende.moderation.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.PlayerStatsService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /playtime [Spieler] (Aliase: /spielzeit, /pt)
 */
public class PlaytimeCommand implements SimpleCommand {

    private final ProxyServer server;
    private final PlayerStatsService statsService;

    public PlaytimeCommand(ProxyServer server, PlayerStatsService statsService) {
        this.server = server;
        this.statsService = statsService;
    }

    @Override
    public void execute(Invocation invocation) {
        String[] args = invocation.arguments();
        String target = args.length >= 1 ? args[0] : null;
        statsService.showPlaytimeAsync(invocation.source(), target);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Player p : server.getAllPlayers()) {
                if (p.getUsername().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getUsername());
                }
            }
            return out;
        }
        return List.of();
    }
}

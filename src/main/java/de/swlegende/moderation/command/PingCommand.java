package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /ping [Spieler] - Zeigt den eigenen Ping oder den Ping eines anderen Spielers an.
 */
public class PingCommand implements SimpleCommand {

    private static final String BRAND_PREFIX =
            "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final ProxyServer server;
    private final MessageService messages;

    public PingCommand(ProxyServer server, MessageService messages) {
        this.server = server;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        Player target;
        boolean self;
        if (args.length == 0 || args[0].isBlank()) {
            if (!(source instanceof Player p)) {
                source.sendMessage(messages.error("Verwendung: /ping <Spieler>"));
                return;
            }
            target = p;
            self = true;
        } else {
            Optional<Player> opt = server.getPlayer(args[0]);
            if (opt.isEmpty()) {
                source.sendMessage(messages.error("Der Spieler '" + args[0] + "' ist aktuell nicht online."));
                return;
            }
            target = opt.get();
            self = (source instanceof Player p && p.getUniqueId().equals(target.getUniqueId()));
        }

        long ping = Math.max(0L, target.getPing());
        String color = ping <= 50 ? "<green>" : (ping <= 120 ? "<yellow>" : "<#FF6B6B>");

        if (self) {
            source.sendMessage(messages.parse(
                    BRAND_PREFIX + "<gray>Dein aktueller Ping beträgt " + color + "<bold>" + ping + "ms</bold><gray>."
            ));
        } else {
            source.sendMessage(messages.parse(
                    BRAND_PREFIX + "<gray>Der Ping von <aqua>" + MessageService.escapeMiniMessage(target.getUsername())
                            + " <gray>beträgt " + color + "<bold>" + ping + "ms</bold><gray>."
            ));
        }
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

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.PlayerStatsService;
import de.swlegende.moderation.util.Permissions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /bananen [Spieler]
 * /bananen set <Spieler> <Anzahl>
 * /bananen add <Spieler> <Anzahl>
 * /bananen remove <Spieler> <Anzahl>
 */
public class BananenCommand implements SimpleCommand {

    private final ProxyServer server;
    private final PlayerStatsService statsService;
    private final MessageService messages;

    public BananenCommand(ProxyServer server, PlayerStatsService statsService, MessageService messages) {
        this.server = server;
        this.statsService = statsService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (args.length == 0) {
            statsService.showBalanceAsync(source, null);
            return;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("set") || sub.equals("add") || sub.equals("remove")) {
            String requiredPerm = switch (sub) {
                case "set" -> Permissions.BANANEN_SET;
                case "add" -> Permissions.BANANEN_ADD;
                default -> Permissions.BANANEN_REMOVE;
            };
            if (!Permissions.has(source, requiredPerm)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 3) {
                source.sendMessage(messages.prefixed("<gray>Verwendung: <yellow>/bananen " + sub + " <Spieler> <Anzahl>"));
                return;
            }
            long amount;
            try {
                amount = Long.parseLong(args[2]);
            } catch (NumberFormatException ex) {
                source.sendMessage(messages.error("Bitte gib eine gültige Zahl an."));
                return;
            }
            if (amount < 0L || (amount == 0L && !sub.equals("set"))) {
                source.sendMessage(messages.error("Bitte gib eine positive Zahl an."));
                return;
            }
            statsService.modifyBananasAsync(source, sub, args[1], amount);
            return;
        }

        // /bananen <Spieler>
        statsService.showBalanceAsync(source, args[0]);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            if (Permissions.has(source, Permissions.BANANEN_SET) && "set".startsWith(prefix)) out.add("set");
            if (Permissions.has(source, Permissions.BANANEN_ADD) && "add".startsWith(prefix)) out.add("add");
            if (Permissions.has(source, Permissions.BANANEN_REMOVE) && "remove".startsWith(prefix)) out.add("remove");
            for (Player p : server.getAllPlayers()) {
                if (p.getUsername().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getUsername());
                }
            }
            return out;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && (sub.equals("set") || sub.equals("add") || sub.equals("remove"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Player p : server.getAllPlayers()) {
                if (p.getUsername().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getUsername());
                }
            }
            return out;
        }

        if (args.length == 3 && (sub.equals("set") || sub.equals("add") || sub.equals("remove"))) {
            return List.of("10", "50", "100", "500", "1000");
        }

        return List.of();
    }
}

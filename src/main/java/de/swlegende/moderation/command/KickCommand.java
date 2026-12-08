package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.Permissions;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /kick <Spieler> [Grund...]
 * Permission: moderation.kick (Schutz: moderation.kick.bypass / moderation.kick.bypass.override)
 */
public class KickCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ModerationService moderationService;
    private final MessageService messages;

    public KickCommand(ProxyServer server, ModerationService moderationService, MessageService messages) {
        this.server = server;
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.KICK)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1) {
            source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/kick <Spieler> [Grund]"));
            return;
        }

        String targetName = args[0];
        String reason = args.length > 1
                ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim()
                : "Kein Grund angegeben";

        moderationService.kickPlayer(source, targetName, reason);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.has(invocation.source(), Permissions.KICK)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            return server.getAllPlayers().stream()
                    .map(Player::getUsername)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.KICK);
    }
}

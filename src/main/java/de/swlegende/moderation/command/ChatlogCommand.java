package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.Permissions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /chatlog <Spieler>
 * Speichert die Chat-Nachrichten der letzten 24 Stunden eines Spielers und sendet sie in den Discord-Chatlog-Kanal.
 */
public class ChatlogCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ModerationService moderationService;
    private final MessageService messages;

    public ChatlogCommand(ProxyServer server, ModerationService moderationService, MessageService messages) {
        this.server = server;
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.CHATLOG)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1 || args[0].isBlank()) {
            source.sendMessage(messages.prefixed("<gray>Verwendung: <yellow>/chatlog <Spieler>"));
            return;
        }

        moderationService.createManualChatlogAsync(source, args[0]);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.CHATLOG)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> suggestions = new ArrayList<>();
            for (Player player : server.getAllPlayers()) {
                if (player.getUsername().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    suggestions.add(player.getUsername());
                }
            }
            return suggestions;
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.CHATLOG);
    }
}

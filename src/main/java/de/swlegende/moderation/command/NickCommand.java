package de.swlegende.moderation.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.NickService;
import de.swlegende.moderation.util.Permissions;

import java.util.Collections;
import java.util.List;

/**
 * /nick — Schaltet den Nick-Modus an oder aus.
 */
public class NickCommand implements SimpleCommand {

    private final NickService nickService;
    private final MessageService messages;

    public NickCommand(NickService nickService, MessageService messages) {
        this.nickService = nickService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        if (!(invocation.source() instanceof Player player)) {
            invocation.source().sendMessage(messages.error("Dieser Befehl kann nur von Spielern ausgeführt werden."));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length >= 1 && !args[0].isBlank()) {
            if (!Permissions.canUseCustomNick(player)) {
                player.sendMessage(messages.noPermission());
                return;
            }
            nickService.nickPlayerCustomAsync(player, args[0].trim());
            return;
        }
        if (!Permissions.canUseNick(player)) {
            player.sendMessage(messages.noPermission());
            return;
        }
        nickService.toggleNickAsync(player);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return Collections.emptyList();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.canUseNick(invocation.source()) || Permissions.canUseCustomNick(invocation.source());
    }
}

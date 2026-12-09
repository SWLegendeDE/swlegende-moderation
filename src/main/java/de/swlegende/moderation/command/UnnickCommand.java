package de.swlegende.moderation.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.NickService;
import de.swlegende.moderation.util.Permissions;

import java.util.Collections;
import java.util.List;

/**
 * /unnick (/unick) — Deaktiviert den aktiven Nickname.
 */
public class UnnickCommand implements SimpleCommand {

    private final NickService nickService;
    private final MessageService messages;

    public UnnickCommand(NickService nickService, MessageService messages) {
        this.nickService = nickService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        if (!(invocation.source() instanceof Player player)) {
            invocation.source().sendMessage(messages.error("Dieser Befehl kann nur von Spielern ausgeführt werden."));
            return;
        }
        if (!Permissions.canUseNick(player)) {
            player.sendMessage(messages.noPermission());
            return;
        }
        nickService.unnickPlayer(player, true);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return Collections.emptyList();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.canUseNick(invocation.source());
    }
}

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.NotifyService;
import de.swlegende.moderation.util.Permissions;

import java.util.List;
import java.util.Locale;

/**
 * /notify on  -> Aktiviert Moderations-Benachrichtigungen im Chat.
 * /notify off -> Deaktiviert Moderations-Benachrichtigungen im Chat.
 * /notify     -> Schaltet den aktuellen Status um.
 */
public class NotifyCommand implements SimpleCommand {

    private final NotifyService notifyService;
    private final MessageService messages;

    public NotifyCommand(NotifyService notifyService, MessageService messages) {
        this.notifyService = notifyService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.NOTIFY)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        if (!(source instanceof Player player)) {
            source.sendMessage(messages.info("Die Konsole erhält automatisch alle Moderations-Benachrichtigungen."));
            return;
        }

        String[] args = invocation.arguments();
        boolean newState;

        if (args.length == 0) {
            newState = !notifyService.isNotifyEnabled(player.getUniqueId());
        } else {
            String arg = args[0].toLowerCase(Locale.ROOT);
            if (arg.equals("on") || arg.equals("an") || arg.equals("true")) {
                newState = true;
            } else if (arg.equals("off") || arg.equals("aus") || arg.equals("false")) {
                newState = false;
            } else {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/notify <on|off>"));
                return;
            }
        }

        notifyService.setNotifyEnabled(player.getUniqueId(), newState);
        if (newState) {
            player.sendMessage(messages.prefixed("<gray>Moderations-Benachrichtigungen wurden <green><bold>aktiviert</bold></green><gray>."));
        } else {
            player.sendMessage(messages.prefixed("<gray>Moderations-Benachrichtigungen wurden <red><bold>deaktiviert</bold></red><gray>."));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.has(invocation.source(), Permissions.NOTIFY)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            return List.of("on", "off").stream()
                    .filter(s -> s.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.NOTIFY);
    }
}

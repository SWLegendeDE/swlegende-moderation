package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.Permissions;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /unban <Spieler|#BanID> [Notiz...]
 */
public class UnbanCommand implements SimpleCommand {

    private final ModerationService moderationService;
    private final MessageService messages;

    public UnbanCommand(ModerationService moderationService, MessageService messages) {
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.UNBAN)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1) {
            source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/unban <Spieler|#BanID> [Notiz]"));
            return;
        }

        String targetOrId = args[0];
        String note = args.length > 1
                ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim()
                : null;

        moderationService.removePunishmentAsync(source, PunishmentType.BAN, targetOrId, note);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.has(invocation.source(), Permissions.UNBAN)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            return moderationService.getCachedActiveBannedNames().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.UNBAN);
    }
}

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
 * /unmute <Spieler|#MuteID> [Notiz...]
 */
public class UnmuteCommand implements SimpleCommand {

    private final ModerationService moderationService;
    private final MessageService messages;

    public UnmuteCommand(ModerationService moderationService, MessageService messages) {
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.UNMUTE)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1) {
            source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/unmute <Spieler|#MuteID> [Notiz]"));
            return;
        }

        String targetOrId = args[0];
        String note = args.length > 1
                ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim()
                : null;

        moderationService.removePunishmentAsync(source, PunishmentType.MUTE, targetOrId, note);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.has(invocation.source(), Permissions.UNMUTE)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            return moderationService.getCachedActiveMutedNames().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.UNMUTE);
    }
}

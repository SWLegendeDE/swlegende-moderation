package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.DurationUtil;
import de.swlegende.moderation.util.Permissions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /shorten ban <Spieler|#BanID> <NeueDauer>
 * /shorten mute <Spieler|#MuteID> <NeueDauer>
 * sowie Direkt-Aliases:
 * /shortenban <Spieler|#BanID> <NeueDauer>
 * /shortenmute <Spieler|#MuteID> <NeueDauer>
 */
public class ShortenCommand implements SimpleCommand {

    private final ModerationService moderationService;
    private final MessageService messages;

    public ShortenCommand(ModerationService moderationService, MessageService messages) {
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String alias = invocation.alias().toLowerCase(Locale.ROOT);
        String[] args = invocation.arguments();

        PunishmentType type;
        String targetOrId;
        String durationStr;

        if (alias.equals("shortenban")) {
            if (!Permissions.canShortenBan(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 2) {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/shortenban <Spieler|#BanID> <NeueDauer>"));
                return;
            }
            type = PunishmentType.BAN;
            targetOrId = args[0];
            durationStr = args[1];
        } else if (alias.equals("shortenmute")) {
            if (!Permissions.canShortenMute(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 2) {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/shortenmute <Spieler|#MuteID> <NeueDauer>"));
                return;
            }
            type = PunishmentType.MUTE;
            targetOrId = args[0];
            durationStr = args[1];
        } else {
            if (!Permissions.canShortenBan(source) && !Permissions.canShortenMute(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 3) {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/shorten <ban|mute> <Spieler|#ID> <NeueDauer>"));
                return;
            }
            String mode = args[0].toLowerCase(Locale.ROOT);
            if (mode.equals("ban")) {
                if (!Permissions.canShortenBan(source)) {
                    source.sendMessage(messages.noPermission());
                    return;
                }
                type = PunishmentType.BAN;
            } else if (mode.equals("mute")) {
                if (!Permissions.canShortenMute(source)) {
                    source.sendMessage(messages.noPermission());
                    return;
                }
                type = PunishmentType.MUTE;
            } else {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/shorten <ban|mute> <Spieler|#ID> <NeueDauer>"));
                return;
            }
            targetOrId = args[1];
            durationStr = args[2];
        }

        long newDurationMs;
        try {
            newDurationMs = DurationUtil.parseDuration(durationStr);
        } catch (IllegalArgumentException ex) {
            source.sendMessage(messages.error("Ungültige Dauer '" + durationStr + "'. Beispiele: 12h, 3d, 7d, 14d, 1M"));
            return;
        }

        moderationService.shortenPunishmentAsync(source, type, targetOrId, newDurationMs);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        String alias = invocation.alias().toLowerCase(Locale.ROOT);
        String[] args = invocation.arguments();

        if (alias.equals("shortenban")) {
            if (!Permissions.canShortenBan(source)) {
                return List.of();
            }
            if (args.length <= 1) {
                String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
                return moderationService.getCachedActiveBannedNames().stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            if (args.length == 2) {
                return filterDurations(args[1], List.of("1d", "3d", "7d", "14d", "1M"));
            }
            return List.of();
        }

        if (alias.equals("shortenmute")) {
            if (!Permissions.canShortenMute(source)) {
                return List.of();
            }
            if (args.length <= 1) {
                String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
                return moderationService.getCachedActiveMutedNames().stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            if (args.length == 2) {
                return filterDurations(args[1], List.of("1h", "6h", "12h", "1d", "3d", "7d", "1M"));
            }
            return List.of();
        }

        // /shorten <ban|mute> <Spieler> <Dauer>
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            List<String> modes = new ArrayList<>();
            if (Permissions.canShortenBan(source) && "ban".startsWith(prefix)) {
                modes.add("ban");
            }
            if (Permissions.canShortenMute(source) && "mute".startsWith(prefix)) {
                modes.add("mute");
            }
            return modes;
        }

        String mode = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            if (mode.equals("ban") && Permissions.canShortenBan(source)) {
                return moderationService.getCachedActiveBannedNames().stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            if (mode.equals("mute") && Permissions.canShortenMute(source)) {
                return moderationService.getCachedActiveMutedNames().stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
        }

        if (args.length == 3) {
            if (mode.equals("ban") && Permissions.canShortenBan(source)) {
                return filterDurations(args[2], List.of("1d", "3d", "7d", "14d", "1M"));
            }
            if (mode.equals("mute") && Permissions.canShortenMute(source)) {
                return filterDurations(args[2], List.of("1h", "6h", "12h", "1d", "3d", "7d", "1M"));
            }
        }

        return List.of();
    }

    private static List<String> filterDurations(String rawPrefix, List<String> options) {
        String prefix = rawPrefix.toLowerCase(Locale.ROOT);
        return options.stream()
                .filter(o -> o.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        String alias = invocation.alias().toLowerCase(Locale.ROOT);
        if (alias.equals("shortenban")) {
            return Permissions.canShortenBan(invocation.source());
        }
        if (alias.equals("shortenmute")) {
            return Permissions.canShortenMute(invocation.source());
        }
        return Permissions.canShortenBan(invocation.source()) || Permissions.canShortenMute(invocation.source());
    }
}

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.config.ReasonTemplate;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.DurationUtil;
import de.swlegende.moderation.util.Permissions;

import java.util.*;

/**
 * /mute -> Zeigt alle erlaubten Mute-Gründe (wie auf Screenshot 2).
 * /mute <Spieler> <Grund-ID> -> Mutet den Spieler mit dem vordefinierten Grund.
 * /mute <Spieler> custom <Dauer|perm> <Grund...> -> Custom-Mute (moderation.mute.custom).
 */
public class MuteCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ConfigManager config;
    private final ModerationService moderationService;
    private final MessageService messages;

    public MuteCommand(ProxyServer server, ConfigManager config, ModerationService moderationService, MessageService messages) {
        this.server = server;
        this.config = config;
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.MUTE)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 2) {
            sendReasonList(source);
            return;
        }

        String targetName = args[0];
        String reasonArg = args[1];

        // Custom Mute: /mute <Spieler> custom <Dauer|perm> <Grund...>
        if (reasonArg.equalsIgnoreCase("custom")) {
            if (!Permissions.has(source, Permissions.MUTE_CUSTOM)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 4) {
                source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/mute <Spieler> custom <Dauer|perm> <Grund...>"));
                return;
            }
            long durationMs;
            try {
                durationMs = DurationUtil.parseDuration(args[2]);
            } catch (IllegalArgumentException ex) {
                source.sendMessage(messages.error("Ungültige Dauer '" + args[2] + "'. Beispiele: 1h, 12h, 3d, 7d, 1M, perm"));
                return;
            }
            String customReason = String.join(" ", Arrays.copyOfRange(args, 3, args.length)).trim();
            if (customReason.isEmpty()) {
                source.sendMessage(messages.error("Bitte gib einen Mute-Grund an."));
                return;
            }
            moderationService.mutePlayerAsync(source, targetName, null, customReason, durationMs);
            return;
        }

        // Standard-Mute über Grund-ID
        int reasonId;
        try {
            reasonId = Integer.parseInt(reasonArg);
        } catch (NumberFormatException ex) {
            source.sendMessage(messages.error("Ungültige Mute-Grund-ID '" + reasonArg + "'. Gib /mute ein, um alle IDs zu sehen."));
            return;
        }

        Optional<ReasonTemplate> templateOpt = config.getMuteReason(reasonId);
        if (templateOpt.isEmpty()) {
            source.sendMessage(messages.error("Es existiert kein Mute-Grund mit der ID " + reasonId + "."));
            return;
        }

        if (!Permissions.canUseMuteReason(source, reasonId)) {
            source.sendMessage(messages.error("Du hast keine Berechtigung für Mute-Grund #" + reasonId + " (" + templateOpt.get().name() + ")."));
            return;
        }

        ReasonTemplate template = templateOpt.get();
        moderationService.mutePlayerAsync(source, targetName, template.id(), template.name(), template.durationMillis());
    }

    private void sendReasonList(CommandSource source) {
        int shown = 0;
        for (ReasonTemplate template : config.getMuteReasons().values()) {
            if (Permissions.canUseMuteReason(source, template.id())) {
                source.sendMessage(messages.formatReasonEntry(template, "mute"));
                shown++;
            }
        }
        if (shown == 0) {
            source.sendMessage(messages.error("Du hast für keinen Mute-Grund eine Berechtigung (moderation.mute.reason.<id>)."));
            return;
        }
        source.sendMessage(messages.muteUsage());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.MUTE)) {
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

        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> suggestions = new ArrayList<>();
            for (ReasonTemplate template : config.getMuteReasons().values()) {
                if (Permissions.canUseMuteReason(source, template.id())) {
                    String idStr = String.valueOf(template.id());
                    if (idStr.startsWith(prefix)) {
                        suggestions.add(idStr);
                    }
                }
            }
            if (Permissions.has(source, Permissions.MUTE_CUSTOM) && "custom".startsWith(prefix)) {
                suggestions.add("custom");
            }
            return suggestions;
        }

        if (args.length == 3 && args[1].equalsIgnoreCase("custom") && Permissions.has(source, Permissions.MUTE_CUSTOM)) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return List.of("1h", "6h", "12h", "1d", "7d", "1M", "perm").stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }

        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.MUTE);
    }
}

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.util.Permissions;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /build           -> Schaltet den eigenen Build-Modus an/aus (Permission: build.use oder moderation.build)
 * /build <Spieler> -> Schaltet den Build-Modus für einen anderen Spieler an/aus (Permission: build.others oder moderation.build.others)
 */
public class BuildCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ModerationService moderationService;
    private final MessageService messages;

    public BuildCommand(ProxyServer server, ModerationService moderationService, MessageService messages) {
        this.server = server;
        this.moderationService = moderationService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        // /build -> Eigener Build-Modus
        if (args.length == 0) {
            if (!Permissions.canUseBuild(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (!(source instanceof Player player)) {
                source.sendMessage(messages.prefixed("<gray>Nutze von der Konsole: <aqua>/build <Spieler>"));
                return;
            }

            boolean enabled = moderationService.toggleBuildMode(source, player);
            if (enabled) {
                player.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde <green><bold>aktiviert</bold></green><gray>."));
            } else {
                player.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde <red><bold>deaktiviert</bold></red><gray>."));
            }
            return;
        }

        // /build <Spieler> -> Build-Modus für anderen Spieler
        String targetName = args[0];
        Optional<Player> targetOpt = server.getPlayer(targetName);
        if (targetOpt.isEmpty()) {
            source.sendMessage(messages.error("Der Spieler '" + targetName + "' ist derzeit nicht online."));
            return;
        }

        Player target = targetOpt.get();
        boolean isSelf = source instanceof Player p && p.getUniqueId().equals(target.getUniqueId());

        if (isSelf) {
            if (!Permissions.canUseBuild(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            boolean enabled = moderationService.toggleBuildMode(source, target);
            if (enabled) {
                target.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde <green><bold>aktiviert</bold></green><gray>."));
            } else {
                target.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde <red><bold>deaktiviert</bold></red><gray>."));
            }
            return;
        }

        if (!Permissions.canUseBuildOthers(source)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        boolean enabled = moderationService.toggleBuildMode(source, target);
        String actorName = source instanceof Player p ? p.getUsername() : ModerationService.CONSOLE_ACTOR_NAME;
        if (enabled) {
            source.sendMessage(messages.prefixed("<gray>Der Build-Modus von <aqua>"
                    + MessageService.escapeMiniMessage(target.getUsername())
                    + " <gray>wurde <green><bold>aktiviert</bold></green><gray>."));
            target.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde von <aqua>"
                    + MessageService.escapeMiniMessage(actorName)
                    + " <green><bold>aktiviert</bold></green><gray>."));
        } else {
            source.sendMessage(messages.prefixed("<gray>Der Build-Modus von <aqua>"
                    + MessageService.escapeMiniMessage(target.getUsername())
                    + " <gray>wurde <red><bold>deaktiviert</bold></red><gray>."));
            target.sendMessage(messages.prefixed("<gray>Dein Build-Modus wurde von <aqua>"
                    + MessageService.escapeMiniMessage(actorName)
                    + " <red><bold>deaktiviert</bold></red><gray>."));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.canUseBuildOthers(source)) {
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
        return Permissions.canUseBuild(invocation.source()) || Permissions.canUseBuildOthers(invocation.source());
    }
}

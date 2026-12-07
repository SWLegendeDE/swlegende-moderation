package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.ModerationPlugin;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.DatabaseManager;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.util.Permissions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /moderation reload      -> Lädt config.yml & Discord-Bot neu (moderation.reload)
 * /moderation status      -> Zeigt Datenbank- und Discord-Bot-Status (moderation.admin)
 * /moderation permissions -> Listet alle LuckPerms-Permissions auf (moderation.admin)
 */
public class ModerationAdminCommand implements SimpleCommand {

    private final ModerationPlugin plugin;
    private final ConfigManager config;
    private final DatabaseManager database;
    private final DiscordBotService discordBot;
    private final MessageService messages;

    public ModerationAdminCommand(
            ModerationPlugin plugin,
            ConfigManager config,
            DatabaseManager database,
            DiscordBotService discordBot,
            MessageService messages
    ) {
        this.plugin = plugin;
        this.config = config;
        this.database = database;
        this.discordBot = discordBot;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (args.length == 0) {
            if (!Permissions.has(source, Permissions.ADMIN) && !Permissions.canReload(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/moderation <reload|status|permissions>"));
            return;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                if (!Permissions.canReload(source)) {
                    source.sendMessage(messages.noPermission());
                    return;
                }
                source.sendMessage(messages.info("Lade Konfiguration und Discord-Bot neu..."));
                plugin.reloadAsync(source);
            }
            case "status" -> {
                if (!Permissions.has(source, Permissions.ADMIN)) {
                    source.sendMessage(messages.noPermission());
                    return;
                }
                boolean dbHealthy = database.isHealthy();
                boolean botConnected = discordBot.isConnected();
                source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
                source.sendMessage(messages.prefixed("<aqua>System-Status"));
                source.sendMessage(messages.parse("<gray>Datenbank: " + (dbHealthy ? "<green>OK" : "<red>FEHLER")
                        + " <dark_gray>(" + config.getDatabaseType().toUpperCase(Locale.ROOT) + ")"));
                source.sendMessage(messages.parse("<gray>Discord-Bot: " + (botConnected ? "<green>" : "<yellow>")
                        + MessageService.escapeMiniMessage(discordBot.getStatusMessage())));
                source.sendMessage(messages.parse("<gray>Ban-Gründe geladen: <aqua>" + config.getBanReasons().size()));
                source.sendMessage(messages.parse("<gray>Mute-Gründe geladen: <aqua>" + config.getMuteReasons().size()));
                source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
            }
            case "permissions", "perms" -> {
                if (!Permissions.has(source, Permissions.ADMIN)) {
                    source.sendMessage(messages.noPermission());
                    return;
                }
                source.sendMessage(messages.prefixed("<aqua>LuckPerms Permissions:"));
                for (String line : Permissions.allDocumentedPermissions()) {
                    String[] parts = line.split(" - ", 2);
                    source.sendMessage(messages.parse("<gray>↳ <aqua>" + parts[0] + " <dark_gray>- <gray>" + (parts.length > 1 ? parts[1] : "")));
                }
            }
            default -> source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/moderation <reload|status|permissions>"));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            List<String> subs = new ArrayList<>();
            if (Permissions.canReload(source) && "reload".startsWith(prefix)) {
                subs.add("reload");
            }
            if (Permissions.has(source, Permissions.ADMIN)) {
                if ("status".startsWith(prefix)) {
                    subs.add("status");
                }
                if ("permissions".startsWith(prefix)) {
                    subs.add("permissions");
                }
            }
            return subs;
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.has(invocation.source(), Permissions.ADMIN)
                || Permissions.canReload(invocation.source());
    }
}

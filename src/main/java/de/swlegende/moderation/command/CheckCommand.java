package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.PlayerProfile;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.PlayerResolver;
import de.swlegende.moderation.util.DurationUtil;
import de.swlegende.moderation.util.Permissions;
import org.slf4j.Logger;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/**
 * /check <Spieler> -> Zeigt aktiven Ban, aktiven Mute und Strafverlauf (mit moderation.history).
 * /check #<ID>     -> Zeigt alle Details zu einer bestimmten Ban- oder Mute-ID.
 */
public class CheckCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final PlayerResolver playerResolver;
    private final MessageService messages;
    private final ExecutorService executor;
    private final Logger logger;

    public CheckCommand(
            ProxyServer server,
            ConfigManager config,
            PunishmentRepository repository,
            PlayerResolver playerResolver,
            MessageService messages,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.repository = repository;
        this.playerResolver = playerResolver;
        this.messages = messages;
        this.executor = executor;
        this.logger = logger;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.has(source, Permissions.CHECK)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1) {
            source.sendMessage(messages.prefixed("<gray>Nutze: <aqua>/check <Spieler|#ID>"));
            return;
        }

        String input = args[0].trim();
        executor.execute(() -> {
            if (input.startsWith("#")) {
                lookupById(source, input);
            } else {
                lookupByPlayer(source, input);
            }
        });
    }

    private void lookupById(CommandSource source, String rawId) {
        long id;
        try {
            id = Long.parseLong(rawId.substring(1));
        } catch (NumberFormatException ex) {
            source.sendMessage(messages.error("Ungültige ID '" + rawId + "'. Beispiel: /check #1805"));
            return;
        }

        try {
            Optional<Punishment> opt = repository.findById(id);
            if (opt.isEmpty()) {
                source.sendMessage(messages.error("Keine Strafe mit der ID #" + id + " gefunden."));
                return;
            }
            Punishment p = opt.get();
            long now = System.currentTimeMillis();
            boolean active = p.isCurrentlyActive(now);
            String typeLabel = p.type() == PunishmentType.BAN ? "Ban" : "Mute";

            source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
            source.sendMessage(messages.prefixed("<aqua>" + typeLabel + "-Details <dark_gray>#" + p.id()
                    + " " + (active ? "<red>[AKTIV]" : "<green>[INAKTIV]")));
            source.sendMessage(messages.parse("<gray>Spieler: <yellow>" + MessageService.escapeMiniMessage(p.targetName())));
            source.sendMessage(messages.parse("<gray>Von: <aqua>" + MessageService.escapeMiniMessage(p.actorName())));
            source.sendMessage(messages.parse("<gray>Grund: <yellow>" + MessageService.escapeMiniMessage(p.reason())));
            source.sendMessage(messages.parse("<gray>Dauer: <yellow>" + DurationUtil.formatDuration(p.durationMillis())
                    + (active ? " <dark_gray>(Rest: <yellow>" + DurationUtil.formatRemaining(p.expiresAt(), now) + "<dark_gray>)" : "")));
            source.sendMessage(messages.parse("<gray>Erstellt am: <yellow>" + DurationUtil.formatTimestamp(p.createdAt(), config.getZoneId())));
            source.sendMessage(messages.parse("<gray>Gültig bis: <yellow>" + DurationUtil.formatTimestamp(p.expiresAt(), config.getZoneId())));
            if (p.shortenedBy() != null) {
                source.sendMessage(messages.parse("<gray>Verkürzt von: <yellow>" + MessageService.escapeMiniMessage(p.shortenedBy())));
            }
            if (p.removedBy() != null) {
                source.sendMessage(messages.parse("<gray>Aufgehoben von: <green>" + MessageService.escapeMiniMessage(p.removedBy())
                        + (p.removedReason() != null ? " <dark_gray>(" + MessageService.escapeMiniMessage(p.removedReason()) + ")" : "")));
            }
            source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
        } catch (SQLException ex) {
            logger.error("Fehler bei /check {}", rawId, ex);
            source.sendMessage(messages.error("Datenbankfehler beim Abrufen der Strafe."));
        }
    }

    private void lookupByPlayer(CommandSource source, String playerName) {
        Optional<PlayerProfile> profileOpt = playerResolver.resolve(playerName);
        if (profileOpt.isEmpty()) {
            source.sendMessage(messages.error("Spieler '" + playerName + "' wurde nicht gefunden."));
            return;
        }

        PlayerProfile profile = profileOpt.get();
        long now = System.currentTimeMillis();

        try {
            Optional<Punishment> activeBan = repository.findActivePunishment(profile.uuid(), PunishmentType.BAN, now);
            Optional<Punishment> activeMute = repository.findActivePunishment(profile.uuid(), PunishmentType.MUTE, now);

            source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
            source.sendMessage(messages.prefixed("<aqua>Strafübersicht für <yellow>" + MessageService.escapeMiniMessage(profile.username())));

            if (activeBan.isPresent()) {
                Punishment b = activeBan.get();
                source.sendMessage(messages.parse("<gray>Aktiver Ban: <red>JA <dark_gray>(<gray>#" + b.id()
                        + "<dark_gray>, <yellow>" + MessageService.escapeMiniMessage(b.reason())
                        + "<dark_gray>, <yellow>" + DurationUtil.formatRemaining(b.expiresAt(), now) + "<dark_gray>)"));
            } else {
                source.sendMessage(messages.parse("<gray>Aktiver Ban: <green>NEIN"));
            }

            if (activeMute.isPresent()) {
                Punishment m = activeMute.get();
                source.sendMessage(messages.parse("<gray>Aktiver Mute: <red>JA <dark_gray>(<gray>#" + m.id()
                        + "<dark_gray>, <yellow>" + MessageService.escapeMiniMessage(m.reason())
                        + "<dark_gray>, <yellow>" + DurationUtil.formatRemaining(m.expiresAt(), now) + "<dark_gray>)"));
            } else {
                source.sendMessage(messages.parse("<gray>Aktiver Mute: <green>NEIN"));
            }

            if (Permissions.has(source, Permissions.HISTORY)) {
                List<Punishment> history = repository.findHistory(profile.uuid(), 10);
                if (!history.isEmpty()) {
                    source.sendMessage(messages.parse("<gray>Letzte Strafen (" + history.size() + "):"));
                    for (Punishment p : history) {
                        String statusTag = p.isCurrentlyActive(now) ? "<red>AKTIV" : "<dark_gray>INAKTIV";
                        source.sendMessage(messages.parse(
                                "<gray>↳ <dark_aqua>#" + p.id()
                                        + " <gray>[" + p.type().name() + "] <yellow>" + MessageService.escapeMiniMessage(p.reason())
                                        + " <dark_gray>[" + DurationUtil.formatDuration(p.durationMillis()) + "] "
                                        + "<gray>von <aqua>" + MessageService.escapeMiniMessage(p.actorName())
                                        + " <dark_gray>(" + statusTag + "<dark_gray>)"
                        ));
                    }
                }
            }

            source.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
        } catch (SQLException ex) {
            logger.error("Fehler bei /check {}", playerName, ex);
            source.sendMessage(messages.error("Datenbankfehler beim Abrufen der Spielerdaten."));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.has(invocation.source(), Permissions.CHECK)) {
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
        return Permissions.has(invocation.source(), Permissions.CHECK);
    }
}

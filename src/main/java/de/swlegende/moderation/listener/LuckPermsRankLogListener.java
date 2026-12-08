package de.swlegende.moderation.listener;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.util.DurationUtil;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.actionlog.Action;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.log.LogBroadcastEvent;
import net.luckperms.api.event.log.LogPublishEvent;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import org.slf4j.Logger;

import java.awt.Color;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lauscht auf LuckPerms-Rangänderungen (Befehle & Web-Editor), sendet kompakte
 * Discord-Embeds mit der passenden Rang-Farbe links und sorgt dafür, dass abgelaufene
 * temporäre Ränge (addtemp/settemp) sofort in Datenbank & Lobby-Tablist entfernt werden.
 */
public class LuckPermsRankLogListener {

    private static final Pattern HEX_PATTERN = Pattern.compile("#([0-9a-fA-F]{6})");
    private static final Pattern LEGACY_COLOR_PATTERN = Pattern.compile("[&§]([0-9a-fA-F])");

    private final ProxyServer server;
    private final ConfigManager config;
    private final DiscordBotService discordBot;
    private final Logger logger;

    private final List<EventSubscription<?>> subscriptions = new ArrayList<>();
    private final Map<String, Long> recentEvents = new ConcurrentHashMap<>();
    private ScheduledExecutorService expiryScheduler;
    private LuckPerms luckPerms;

    public LuckPermsRankLogListener(ProxyServer server, ConfigManager config, DiscordBotService discordBot, Logger logger) {
        this.server = server;
        this.config = config;
        this.discordBot = discordBot;
        this.logger = logger;
    }

    public void register() {
        try {
            this.luckPerms = LuckPermsProvider.get();
            subscriptions.add(luckPerms.getEventBus().subscribe(LogPublishEvent.class, e -> handleAction(e.getEntry())));
            subscriptions.add(luckPerms.getEventBus().subscribe(LogBroadcastEvent.class, e -> handleAction(e.getEntry())));

            // Prüft alle 2 Sekunden alle Online-Spieler auf abgelaufene temporäre Ränge,
            // entfernt sie sofort aus der DB und pusht ein Live-Update an alle Server (inkl. Lobby-Tablist).
            this.expiryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "SWLegende-TempRank-Expiry");
                t.setDaemon(true);
                return t;
            });
            this.expiryScheduler.scheduleAtFixedRate(this::auditExpiredTempRanks, 2, 2, TimeUnit.SECONDS);

            logger.info("LuckPerms Rang-Log-Listener & Temp-Rang-Expiry-Sync erfolgreich registriert!");
        } catch (IllegalStateException | NoClassDefFoundError ex) {
            logger.warn("LuckPerms wurde nicht gefunden — Rang-Log ist deaktiviert: {}", ex.getMessage());
        }
    }

    public void unregister() {
        if (expiryScheduler != null) {
            expiryScheduler.shutdownNow();
            expiryScheduler = null;
        }
        for (EventSubscription<?> sub : subscriptions) {
            try {
                sub.close();
            } catch (Exception ignored) {
            }
        }
        subscriptions.clear();
    }

    private void auditExpiredTempRanks() {
        if (luckPerms == null || server == null) {
            return;
        }
        for (Player player : server.getAllPlayers()) {
            try {
                User user = luckPerms.getUserManager().getUser(player.getUniqueId());
                if (user == null) {
                    continue;
                }
                boolean hasExpired = user.getNodes().stream().anyMatch(Node::hasExpired);
                if (hasExpired) {
                    user.auditTemporaryNodes();
                    luckPerms.getUserManager().saveUser(user).thenRun(() ->
                            luckPerms.getMessagingService().ifPresent(ms -> {
                                ms.pushUserUpdate(user);
                                ms.pushUpdate();
                            })
                    );
                }
            } catch (Exception ex) {
                logger.debug("Fehler beim Prüfen abgelaufener Temp-Ränge für {}: {}", player.getUsername(), ex.getMessage());
            }
        }
    }

    private void handleAction(Action action) {
        if (action == null || action.getTarget().getType() != Action.Target.Type.USER) {
            return;
        }

        String rawActor = action.getSource().getName();
        String actor = cleanActorName(rawActor);
        String target = action.getTarget().getName();
        String description = action.getDescription();

        ParsedRankAction parsed = parseActionDescription(description);
        if (parsed == null) {
            return;
        }

        // Deduplizierung zwischen LogPublishEvent & LogBroadcastEvent (5 Sekunden Fenster)
        long now = System.currentTimeMillis();
        String dedupKey = actor + "|" + target + "|" + parsed.removed() + "|" + parsed.groupName() + "|" + parsed.durationText();
        Long lastSeen = recentEvents.put(dedupKey, now);
        if (lastSeen != null && (now - lastSeen) < 5_000L) {
            return;
        }
        if (recentEvents.size() > 200) {
            recentEvents.entrySet().removeIf(e -> (now - e.getValue()) > 15_000L);
        }

        String rankDisplay = resolveDisplayName(parsed.groupName());
        Color rankColor = resolveRankColor(parsed.groupName(), rankDisplay);

        String message;
        if (parsed.removed()) {
            message = String.format("%s removed the rank %s from %s", actor, rankDisplay, target);
        } else if (parsed.durationText() == null || parsed.durationText().equalsIgnoreCase("lifetime")) {
            message = String.format("%s added the rank %s to %s for lifetime", actor, rankDisplay, target);
        } else {
            message = String.format("%s added the rank %s to %s for %s", actor, rankDisplay, target, parsed.durationText());
        }

        discordBot.logRankChange(message, rankColor);
    }

    // -------------------------------------------------------------------------
    // Action Description Parser (auch direkt per Unit-Tests verifiziert)
    // -------------------------------------------------------------------------

    public record ParsedRankAction(boolean removed, String groupName, String durationText) {
    }

    public static ParsedRankAction parseActionDescription(String rawDescription) {
        if (rawDescription == null || rawDescription.isBlank()) {
            return null;
        }
        String desc = rawDescription.trim();
        String[] parts = desc.split("\\s+");
        if (parts.length < 3) {
            return null;
        }

        String head = parts[0].toLowerCase(Locale.ROOT);
        String sub = parts[1].toLowerCase(Locale.ROOT);

        // Standard LuckPerms Befehle: parent add / set / addtemp / settemp / remove / removetemp
        if (head.equals("parent")) {
            String groupName = parts[2];
            return switch (sub) {
                case "add", "set" -> new ParsedRankAction(false, groupName, "lifetime");
                case "addtemp", "settemp" -> {
                    String duration = extractDuration(parts, 3);
                    yield new ParsedRankAction(false, groupName, duration != null ? duration : "lifetime");
                }
                case "remove", "removetemp" -> new ParsedRankAction(true, groupName, null);
                default -> null;
            };
        }

        // LuckPerms Web-Editor: webeditor add group.<rank> true [duration] / webeditor remove group.<rank> true
        if (head.equals("webeditor") && parts[2].toLowerCase(Locale.ROOT).startsWith("group.")) {
            String groupName = parts[2].substring("group.".length());
            if (groupName.isBlank()) {
                return null;
            }
            if (sub.equals("add")) {
                // parts[3] ist meistens "true" oder "false"
                if (parts.length >= 4 && parts[3].equalsIgnoreCase("false")) {
                    return null;
                }
                String duration = parts.length >= 5 ? extractDuration(parts, 4) : null;
                return new ParsedRankAction(false, groupName, duration != null ? duration : "lifetime");
            }
            if (sub.equals("remove")) {
                return new ParsedRankAction(true, groupName, null);
            }
        }

        return null;
    }

    private static String extractDuration(String[] parts, int startIndex) {
        if (startIndex >= parts.length) {
            return null;
        }
        StringBuilder compact = new StringBuilder();
        List<String> rawTokens = new ArrayList<>();

        for (int i = startIndex; i < parts.length; i++) {
            String token = parts[i].trim();
            String lower = token.toLowerCase(Locale.ROOT);
            // LuckPerms Modifier & Contexts überspringen (z.B. accumulate, replace, deny, server=lobby)
            if (lower.equals("accumulate") || lower.equals("replace") || lower.equals("deny") || token.contains("=")) {
                continue;
            }
            rawTokens.add(token);
            compact.append(normalizeUnitToken(token));
        }

        if (rawTokens.isEmpty()) {
            return null;
        }

        // Versuche saubere Formatierung über DurationUtil (z.B. "3M 0d 0h", "7d 0h 0m", "12h 0m 0s")
        try {
            long ms = DurationUtil.parseDuration(compact.toString());
            if (ms > 0) {
                return DurationUtil.formatDuration(ms);
            }
        } catch (IllegalArgumentException ignored) {
        }

        return String.join(" ", rawTokens);
    }

    private static String normalizeUnitToken(String token) {
        // LuckPerms loggt oft z.B. "7d", "30d", "1mo", "2w", "12h", "30m"
        String lower = token.toLowerCase(Locale.ROOT);
        if (lower.endsWith("mo") && lower.length() > 2) {
            return lower.substring(0, lower.length() - 2) + "M";
        }
        if (lower.endsWith("months") && lower.length() > 6) {
            return lower.substring(0, lower.length() - 6) + "M";
        }
        if (lower.endsWith("month") && lower.length() > 5) {
            return lower.substring(0, lower.length() - 5) + "M";
        }
        return token;
    }

    public static String cleanActorName(String rawActor) {
        if (rawActor == null || rawActor.isBlank()) {
            return "Console";
        }
        int atIdx = rawActor.indexOf('@');
        return atIdx > 0 ? rawActor.substring(0, atIdx) : rawActor;
    }

    // -------------------------------------------------------------------------
    // Display Name & Rank Color Resolution
    // -------------------------------------------------------------------------

    private String resolveDisplayName(String groupName) {
        if (luckPerms != null) {
            Group group = luckPerms.getGroupManager().getGroup(groupName);
            if (group != null) {
                String display = group.getDisplayName();
                if (display != null && !display.isBlank()) {
                    return display;
                }
            }
        }
        if (groupName == null || groupName.isEmpty()) {
            return "Unknown";
        }
        return Character.toUpperCase(groupName.charAt(0)) + groupName.substring(1);
    }

    private Color resolveRankColor(String groupName, String displayName) {
        Map<String, String> configured = config.getDiscordRankColors();
        String gKey = groupName.toLowerCase(Locale.ROOT);
        String dKey = displayName.toLowerCase(Locale.ROOT);

        String hex = configured.get(gKey);
        if (hex == null) {
            hex = configured.get(dKey);
        }
        Color parsed = parseHexColor(hex);
        if (parsed != null) {
            return parsed;
        }

        // Fallback: Farbe direkt aus dem LuckPerms-Prefix der Gruppe auslesen
        if (luckPerms != null) {
            Group group = luckPerms.getGroupManager().getGroup(groupName);
            if (group != null) {
                String prefix = group.getCachedData().getMetaData().getPrefix();
                Color fromPrefix = extractColorFromPrefix(prefix);
                if (fromPrefix != null) {
                    return fromPrefix;
                }
            }
        }

        return new Color(0x95A5A6);
    }

    public static Color extractColorFromPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        Matcher hexMatcher = HEX_PATTERN.matcher(prefix);
        // Falls Gradient (<gradient:#880000:#ff3838>), liefert der zweite/hellere oder erste Hex eine schöne Farbe
        String foundHex = null;
        while (hexMatcher.find()) {
            foundHex = "#" + hexMatcher.group(1);
        }
        if (foundHex != null) {
            return parseHexColor(foundHex);
        }

        Matcher legacyMatcher = LEGACY_COLOR_PATTERN.matcher(prefix);
        if (legacyMatcher.find()) {
            return legacyCodeToColor(Character.toLowerCase(legacyMatcher.group(1).charAt(0)));
        }
        return null;
    }

    private static Color parseHexColor(String hex) {
        if (hex == null || hex.isBlank()) {
            return null;
        }
        String cleaned = hex.trim();
        if (cleaned.startsWith("#")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.length() != 6) {
            return null;
        }
        try {
            return new Color(Integer.parseInt(cleaned, 16));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Color legacyCodeToColor(char code) {
        return switch (code) {
            case '0' -> new Color(0x000000);
            case '1' -> new Color(0x0000AA);
            case '2' -> new Color(0x00AA00);
            case '3' -> new Color(0x00AAAA);
            case '4' -> new Color(0xAA0000);
            case '5' -> new Color(0xAA00AA);
            case '6' -> new Color(0xFFAA00);
            case '7' -> new Color(0xAAAAAA);
            case '8' -> new Color(0x555555);
            case '9' -> new Color(0x5555FF);
            case 'a' -> new Color(0x55FF55);
            case 'b' -> new Color(0x55FFFF);
            case 'c' -> new Color(0xFF5555);
            case 'd' -> new Color(0xFF55FF);
            case 'e' -> new Color(0xFFFF55);
            case 'f' -> new Color(0xFFFFFF);
            default -> null;
        };
    }
}

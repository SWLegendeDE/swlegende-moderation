package de.swlegende.moderation.service;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.database.PunishmentRepository.PlayerStats;
import de.swlegende.moderation.model.PlayerProfile;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Verwaltet Bananen (Coins), Playtime und Live-Scoreboard-Synchronisation an Backend-Server (Lobby).
 */
public class PlayerStatsService {

    private static final String BANANA_GLYPH = "\uE101";
    private static final String BRAND_PREFIX = "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final ProxyServer server;
    private final PunishmentRepository repository;
    private final PlayerResolver playerResolver;
    private final MessageService messages;
    private final ExecutorService executor;
    private final Logger logger;

    private final Map<UUID, Long> lastFlushMillis = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedBananas = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedBasePlaytime = new ConcurrentHashMap<>();
    private ScheduledExecutorService scheduler;
    private EventSubscription<UserDataRecalculateEvent> lpRecalcSub;

    public PlayerStatsService(
            ProxyServer server,
            PunishmentRepository repository,
            PlayerResolver playerResolver,
            MessageService messages,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.repository = repository;
        this.playerResolver = playerResolver;
        this.messages = messages;
        this.executor = executor;
        this.logger = logger;
    }

    public void start() {
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SWLegende-Stats-Sync");
            t.setDaemon(true);
            return t;
        });
        // Alle 5 Sekunden Scoreboard-Stats (Rang, Bananen, Playtime) synchronisieren
        this.scheduler.scheduleAtFixedRate(this::syncAllOnline, 5, 5, TimeUnit.SECONDS);
        // Alle 60 Sekunden Playtime sauber in die Datenbank schreiben
        this.scheduler.scheduleAtFixedRate(this::flushAllPlaytime, 60, 60, TimeUnit.SECONDS);

        // Sofortige Scoreboard-Aktualisierung bei jeder LuckPerms-Rangänderung
        try {
            LuckPerms lp = LuckPermsProvider.get();
            this.lpRecalcSub = lp.getEventBus().subscribe(UserDataRecalculateEvent.class, event -> {
                UUID uuid = event.getUser().getUniqueId();
                server.getPlayer(uuid).ifPresent(player ->
                        pushStatsToBackend(player, cachedBananas.getOrDefault(uuid, 0L), getCurrentPlaytimeSeconds(uuid))
                );
            });
        } catch (Throwable ignored) {
        }
    }

    public void stop() {
        if (lpRecalcSub != null) {
            lpRecalcSub.close();
            lpRecalcSub = null;
        }
        flushAllPlaytime();
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    public void onPlayerJoin(Player player) {
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        lastFlushMillis.put(uuid, now);
        executor.execute(() -> {
            try {
                PlayerStats stats = repository.getOrCreatePlayerStats(uuid, player.getUsername());
                cachedBananas.put(uuid, stats.bananas());
                cachedBasePlaytime.put(uuid, stats.playtimeSeconds());
                pushStatsToBackend(player, stats.bananas(), stats.playtimeSeconds());
            } catch (SQLException ex) {
                logger.warn("Fehler beim Laden der Spieler-Stats für {}: {}", player.getUsername(), ex.getMessage());
            }
        });
    }

    public void onPlayerServerConnect(Player player) {
        UUID uuid = player.getUniqueId();
        lastFlushMillis.putIfAbsent(uuid, System.currentTimeMillis());
        executor.execute(() -> {
            try {
                if (!cachedBananas.containsKey(uuid)) {
                    PlayerStats stats = repository.getOrCreatePlayerStats(uuid, player.getUsername());
                    cachedBananas.put(uuid, stats.bananas());
                    cachedBasePlaytime.put(uuid, stats.playtimeSeconds());
                }
                pushStatsToBackend(player, cachedBananas.getOrDefault(uuid, 0L), getCurrentPlaytimeSeconds(uuid));
            } catch (SQLException ex) {
                logger.warn("Fehler beim Sync der Stats für {}: {}", player.getUsername(), ex.getMessage());
            }
        });
    }

    public void onPlayerDisconnect(Player player) {
        UUID uuid = player.getUniqueId();
        String name = player.getUsername();
        Long last = lastFlushMillis.remove(uuid);
        cachedBananas.remove(uuid);
        cachedBasePlaytime.remove(uuid);
        if (last != null) {
            long deltaSec = Math.max(0L, (System.currentTimeMillis() - last) / 1000L);
            if (deltaSec > 0L) {
                executor.execute(() -> {
                    try {
                        repository.addPlaytimeSeconds(uuid, name, deltaSec);
                    } catch (SQLException ex) {
                        logger.warn("Fehler beim Speichern der Playtime für {}: {}", name, ex.getMessage());
                    }
                });
            }
        }
    }

    private void flushAllPlaytime() {
        long now = System.currentTimeMillis();
        for (Player player : server.getAllPlayers()) {
            UUID uuid = player.getUniqueId();
            Long last = lastFlushMillis.put(uuid, now);
            if (last == null) {
                continue;
            }
            long deltaSec = Math.max(0L, (now - last) / 1000L);
            if (deltaSec > 0L) {
                try {
                    long total = repository.addPlaytimeSeconds(uuid, player.getUsername(), deltaSec);
                    cachedBasePlaytime.put(uuid, total);
                } catch (SQLException ex) {
                    logger.warn("Fehler beim Playtime-Flush für {}: {}", player.getUsername(), ex.getMessage());
                }
            }
        }
    }

    public void syncNowAsync() {
        executor.execute(this::syncAllOnline);
    }

    private void syncAllOnline() {
        for (Player player : server.getAllPlayers()) {
            UUID uuid = player.getUniqueId();
            long bananas = cachedBananas.getOrDefault(uuid, 0L);
            long playtime = getCurrentPlaytimeSeconds(uuid);
            pushStatsToBackend(player, bananas, playtime);
        }
    }

    private long getCurrentPlaytimeSeconds(UUID uuid) {
        long base = cachedBasePlaytime.getOrDefault(uuid, 0L);
        Long last = lastFlushMillis.get(uuid);
        long extra = last != null ? Math.max(0L, (System.currentTimeMillis() - last) / 1000L) : 0L;
        return base + extra;
    }

    private void pushStatsToBackend(Player player, long bananas, long playtimeSeconds) {
        String rankGroup = resolvePrimaryRankGroup(player.getUniqueId());
        String payload = "STATS:" + rankGroup + "|" + bananas + "|" + playtimeSeconds;
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        player.getCurrentServer().ifPresent(conn -> conn.sendPluginMessage(ModerationService.MUTE_SYNC_CHANNEL, bytes));
    }

    private String resolvePrimaryRankGroup(UUID uuid) {
        try {
            LuckPerms lp = LuckPermsProvider.get();
            User user = lp.getUserManager().getUser(uuid);
            if (user != null) {
                Collection<Group> groups = user.getInheritedGroups(user.getQueryOptions());
                Group highest = null;
                int highestWeight = Integer.MIN_VALUE;
                for (Group g : groups) {
                    int w = g.getWeight().orElse(0);
                    if (highest == null || w > highestWeight) {
                        highest = g;
                        highestWeight = w;
                    }
                }
                if (highest != null && highest.getName() != null && !highest.getName().isBlank()) {
                    return highest.getName().toLowerCase(Locale.ROOT);
                }
                if (user.getPrimaryGroup() != null && !user.getPrimaryGroup().isBlank()) {
                    return user.getPrimaryGroup().toLowerCase(Locale.ROOT);
                }
            }
        } catch (Throwable ignored) {
        }
        return "default";
    }

    // -------------------------------------------------------------------------
    // /bananen Befehle (Balance, Set, Add, Remove)
    // -------------------------------------------------------------------------

    public void showBalanceAsync(CommandSource source, String targetInput) {
        executor.execute(() -> {
            try {
                PlayerProfile target;
                boolean self = false;
                if (targetInput == null || targetInput.isBlank()) {
                    if (!(source instanceof Player p)) {
                        source.sendMessage(messages.error("Verwendung: /bananen <Spieler>"));
                        return;
                    }
                    target = new PlayerProfile(p.getUniqueId(), p.getUsername());
                    self = true;
                } else {
                    Optional<PlayerProfile> resolved = playerResolver.resolve(targetInput);
                    if (resolved.isEmpty()) {
                        source.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
                        return;
                    }
                    target = resolved.get();
                    self = (source instanceof Player p && p.getUniqueId().equals(target.uuid()));
                }

                PlayerStats stats = repository.getOrCreatePlayerStats(target.uuid(), target.username());
                String formatted = formatNumber(stats.bananas());
                if (self) {
                    source.sendMessage(messages.parse(
                            BRAND_PREFIX + "<gray>Du hast aktuell <yellow>" + formatted + " " + BANANA_GLYPH + " Bananen<gray>."
                    ));
                } else {
                    source.sendMessage(messages.parse(
                            BRAND_PREFIX + "<aqua>" + MessageService.escapeMiniMessage(target.username())
                                    + " <gray>hat aktuell <yellow>" + formatted + " " + BANANA_GLYPH + " Bananen<gray>."
                    ));
                }
            } catch (SQLException ex) {
                logger.error("Fehler beim Abrufen der Bananen", ex);
                source.sendMessage(messages.error("Datenbankfehler beim Abrufen der Bananen."));
            }
        });
    }

    public void modifyBananasAsync(CommandSource source, String mode, String targetInput, long amount) {
        executor.execute(() -> {
            Optional<PlayerProfile> resolved = playerResolver.resolve(targetInput);
            if (resolved.isEmpty()) {
                source.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
                return;
            }
            PlayerProfile target = resolved.get();
            try {
                long updated;
                String actionText;
                switch (mode) {
                    case "set" -> {
                        updated = repository.setBananas(target.uuid(), target.username(), amount);
                        actionText = "<gray>Die Bananen von <aqua>" + MessageService.escapeMiniMessage(target.username())
                                + " <gray>wurden auf <yellow>" + formatNumber(updated) + " " + BANANA_GLYPH + " <gray>gesetzt.";
                    }
                    case "add" -> {
                        updated = repository.addBananas(target.uuid(), target.username(), amount);
                        actionText = "<aqua>" + MessageService.escapeMiniMessage(target.username())
                                + " <gray>hat <green>+" + formatNumber(amount) + " " + BANANA_GLYPH
                                + " <gray>erhalten <dark_gray>(<gray>Neu: <yellow>" + formatNumber(updated) + " " + BANANA_GLYPH + "<dark_gray>)<gray>.";
                    }
                    case "remove" -> {
                        updated = repository.addBananas(target.uuid(), target.username(), -amount);
                        actionText = "<aqua>" + MessageService.escapeMiniMessage(target.username())
                                + " <gray>wurden <#FF6B6B>-" + formatNumber(amount) + " " + BANANA_GLYPH
                                + " <gray>entfernt <dark_gray>(<gray>Neu: <yellow>" + formatNumber(updated) + " " + BANANA_GLYPH + "<dark_gray>)<gray>.";
                    }
                    default -> {
                        return;
                    }
                }

                cachedBananas.put(target.uuid(), updated);
                server.getPlayer(target.uuid()).ifPresent(online ->
                        pushStatsToBackend(online, updated, getCurrentPlaytimeSeconds(target.uuid()))
                );
                source.sendMessage(messages.parse(BRAND_PREFIX + actionText));
            } catch (SQLException ex) {
                logger.error("Fehler beim Aktualisieren der Bananen für {}", target.username(), ex);
                source.sendMessage(messages.error("Datenbankfehler beim Aktualisieren der Bananen."));
            }
        });
    }

    private static String formatNumber(long n) {
        return NumberFormat.getIntegerInstance(Locale.GERMANY).format(n);
    }

    // -------------------------------------------------------------------------
    // /playtime & /rang Befehle
    // -------------------------------------------------------------------------

    public void showPlaytimeAsync(CommandSource source, String targetInput) {
        executor.execute(() -> {
            try {
                PlayerProfile target;
                boolean self;
                if (targetInput == null || targetInput.isBlank()) {
                    if (!(source instanceof Player p)) {
                        source.sendMessage(messages.error("Verwendung: /playtime <Spieler>"));
                        return;
                    }
                    target = new PlayerProfile(p.getUniqueId(), p.getUsername());
                    self = true;
                } else {
                    Optional<PlayerProfile> resolved = playerResolver.resolve(targetInput);
                    if (resolved.isEmpty()) {
                        source.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
                        return;
                    }
                    target = resolved.get();
                    self = (source instanceof Player p && p.getUniqueId().equals(target.uuid()));
                }

                long totalSeconds;
                if (server.getPlayer(target.uuid()).isPresent() && lastFlushMillis.containsKey(target.uuid())) {
                    totalSeconds = getCurrentPlaytimeSeconds(target.uuid());
                } else {
                    totalSeconds = repository.getOrCreatePlayerStats(target.uuid(), target.username()).playtimeSeconds();
                }

                String formatted = formatPlaytimeReadable(totalSeconds);
                if (self) {
                    source.sendMessage(messages.parse(
                            BRAND_PREFIX + "<gray>Deine Spielzeit beträgt <gradient:#00FF2A:#008018><bold>" + formatted + "</bold></gradient><gray>."
                    ));
                } else {
                    source.sendMessage(messages.parse(
                            BRAND_PREFIX + "<gray>Spielzeit von <aqua>" + MessageService.escapeMiniMessage(target.username())
                                    + "<gray>: <gradient:#00FF2A:#008018><bold>" + formatted + "</bold></gradient>"
                    ));
                }
            } catch (SQLException ex) {
                logger.error("Fehler beim Abrufen der Spielzeit", ex);
                source.sendMessage(messages.error("Datenbankfehler beim Abrufen der Spielzeit."));
            }
        });
    }

    public void showRankAsync(CommandSource source, String targetInput) {
        executor.execute(() -> {
            PlayerProfile target;
            boolean self;
            if (targetInput == null || targetInput.isBlank()) {
                if (!(source instanceof Player p)) {
                    source.sendMessage(messages.error("Verwendung: /rang <Spieler>"));
                    return;
                }
                target = new PlayerProfile(p.getUniqueId(), p.getUsername());
                self = true;
            } else {
                Optional<PlayerProfile> resolved = playerResolver.resolve(targetInput);
                if (resolved.isEmpty()) {
                    source.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
                    return;
                }
                target = resolved.get();
                self = (source instanceof Player p && p.getUniqueId().equals(target.uuid()));
            }

            String groupName = "default";
            String expirySuffix = "";
            try {
                LuckPerms lp = LuckPermsProvider.get();
                User user = lp.getUserManager().getUser(target.uuid());
                if (user == null) {
                    user = lp.getUserManager().loadUser(target.uuid()).join();
                }
                if (user != null) {
                    Collection<Group> groups = user.getInheritedGroups(user.getQueryOptions());
                    Group highest = null;
                    int highestWeight = Integer.MIN_VALUE;
                    for (Group g : groups) {
                        int w = g.getWeight().orElse(0);
                        if (highest == null || w > highestWeight) {
                            highest = g;
                            highestWeight = w;
                        }
                    }
                    if (highest != null && highest.getName() != null && !highest.getName().isBlank()) {
                        groupName = highest.getName().toLowerCase(Locale.ROOT);
                    } else if (user.getPrimaryGroup() != null && !user.getPrimaryGroup().isBlank()) {
                        groupName = user.getPrimaryGroup().toLowerCase(Locale.ROOT);
                    }

                    // Prüfen, ob der aktuelle höchste Rang temporär ist
                    final String finalGroup = groupName;
                    for (net.luckperms.api.node.Node node : user.getNodes()) {
                        if (node instanceof net.luckperms.api.node.types.InheritanceNode inh
                                && inh.getGroupName().equalsIgnoreCase(finalGroup)
                                && inh.hasExpiry()
                                && !inh.hasExpired()
                                && inh.getExpiry() != null) {
                            long remMillis = inh.getExpiry().toEpochMilli() - System.currentTimeMillis();
                            if (remMillis > 0L) {
                                expirySuffix = " <dark_gray>(<gray>Restzeit: <yellow>"
                                        + de.swlegende.moderation.util.DurationUtil.formatDuration(remMillis)
                                        + "<dark_gray>)";
                            }
                            break;
                        }
                    }
                }
            } catch (Throwable ex) {
                logger.debug("Konnte LuckPerms-Rang für {} nicht laden: {}", target.username(), ex.getMessage());
            }

            String rankDisplay = formatRankDisplay(groupName);
            if (self) {
                source.sendMessage(messages.parse(
                        BRAND_PREFIX + "<gray>Dein aktueller Rang: " + rankDisplay + expirySuffix
                ));
            } else {
                source.sendMessage(messages.parse(
                        BRAND_PREFIX + "<gray>Aktueller Rang von <aqua>" + MessageService.escapeMiniMessage(target.username())
                                + "<gray>: " + rankDisplay + expirySuffix
                ));
            }
        });
    }

    private static String formatRankDisplay(String group) {
        String key = (group == null || group.isBlank()) ? "default" : group.toLowerCase(Locale.ROOT);
        return switch (key) {
            case "administrator" -> "<gradient:#880000:#ff3838><bold>Administrator</bold></gradient>";
            case "seniordeveloper" -> "<gradient:#00c6ff:#0072ff><bold>Senior Developer</bold></gradient>";
            case "seniormoderator" -> "<gradient:#f93434:#c11a1a><bold>Senior Moderator</bold></gradient>";
            case "seniorcontent" -> "<gradient:#ff2e9d:#ff8fd1><bold>Senior Content</bold></gradient>";
            case "developer" -> "<gradient:#00c6ff:#0072ff><bold>Developer</bold></gradient>";
            case "moderator" -> "<gradient:#f93434:#c11a1a><bold>Moderator</bold></gradient>";
            case "supporter" -> "<#55FF55><bold>Supporter</bold>";
            case "builder" -> "<#FFAA00><bold>Builder</bold>";
            case "creator" -> "<#AA55FF><bold>Creator</bold>";
            case "default" -> "<#AAAAAA>Kein Rang";
            default -> "<yellow>" + MessageService.escapeMiniMessage(
                    Character.toUpperCase(key.charAt(0)) + key.substring(1)
            );
        };
    }

    private static String formatPlaytimeReadable(long totalSeconds) {
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (days > 0) {
            return days + "d " + hours + "h " + minutes + "m";
        }
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }
}

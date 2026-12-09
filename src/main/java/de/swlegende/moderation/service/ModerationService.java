package de.swlegende.moderation.service;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.model.PlayerProfile;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;
import de.swlegende.moderation.util.DurationUtil;
import de.swlegende.moderation.util.Permissions;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * Kern-Service für alle Moderationsaktionen (Ban, Mute, Unban, Unmute, Shorten) sowie In-Memory-Caches.
 */
public class ModerationService {

    public static final String CONSOLE_ACTOR_NAME = "Console/Server";
    public static final MinecraftChannelIdentifier MUTE_SYNC_CHANNEL =
            MinecraftChannelIdentifier.create("swlegende", "moderation");

    private final ProxyServer server;
    private final PunishmentRepository repository;
    private final PlayerResolver playerResolver;
    private final MessageService messages;
    private final NotifyService notifyService;
    private final DiscordBotService discordBot;
    private final ExecutorService executor;
    private final Logger logger;

    private final Map<UUID, Punishment> activeMuteCache = new ConcurrentHashMap<>();
    private final Set<UUID> buildModePlayers = ConcurrentHashMap.newKeySet();
    private final List<String> activeBannedNamesCache = new CopyOnWriteArrayList<>();
    private final List<String> activeMutedNamesCache = new CopyOnWriteArrayList<>();

    public ModerationService(
            ProxyServer server,
            PunishmentRepository repository,
            PlayerResolver playerResolver,
            MessageService messages,
            NotifyService notifyService,
            DiscordBotService discordBot,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.repository = repository;
        this.playerResolver = playerResolver;
        this.messages = messages;
        this.notifyService = notifyService;
        this.discordBot = discordBot;
        this.executor = executor;
        this.logger = logger;
    }

    public void refreshActiveNameCachesAsync() {
        executor.execute(this::refreshActiveNameCaches);
    }

    private void refreshActiveNameCaches() {
        long now = System.currentTimeMillis();
        try {
            List<String> banned = repository.findActiveTargetNames(PunishmentType.BAN, now);
            activeBannedNamesCache.clear();
            activeBannedNamesCache.addAll(banned);

            List<String> muted = repository.findActiveTargetNames(PunishmentType.MUTE, now);
            activeMutedNamesCache.clear();
            activeMutedNamesCache.addAll(muted);
        } catch (SQLException ex) {
            logger.warn("Konnte aktive Straf-Namens-Caches nicht aktualisieren: {}", ex.getMessage());
        }
    }

    public List<String> getCachedActiveBannedNames() {
        return activeBannedNamesCache;
    }

    public List<String> getCachedActiveMutedNames() {
        return activeMutedNamesCache;
    }

    // -------------------------------------------------------------------------
    // Online Mute Cache & Login Checks
    // -------------------------------------------------------------------------

    public Optional<Punishment> checkActiveBan(UUID uuid) throws SQLException {
        return repository.findActivePunishment(uuid, PunishmentType.BAN, System.currentTimeMillis());
    }

    public void loadActiveMuteAsync(UUID uuid) {
        executor.execute(() -> {
            try {
                Optional<Punishment> mute = repository.findActivePunishment(uuid, PunishmentType.MUTE, System.currentTimeMillis());
                if (mute.isPresent()) {
                    activeMuteCache.put(uuid, mute.get());
                    server.getPlayer(uuid).ifPresent(p -> syncMuteToBackend(p, mute.get()));
                } else {
                    activeMuteCache.remove(uuid);
                    server.getPlayer(uuid).ifPresent(this::syncUnmuteToBackend);
                }
            } catch (SQLException ex) {
                logger.error("Fehler beim Laden des aktiven Mutes für {}", uuid, ex);
            }
        });
    }

    public void syncCurrentMuteStateToBackend(Player player) {
        Optional<Punishment> mute = getCachedActiveMute(player.getUniqueId());
        if (mute.isPresent()) {
            syncMuteToBackend(player, mute.get());
        } else {
            syncUnmuteToBackend(player);
        }
    }

    public void syncMuteToBackend(Player player, Punishment mute) {
        long expiresAt = mute.isPermanent() ? DurationUtil.PERMANENT : mute.expiresAt();
        byte[] payload = ("MUTE:" + expiresAt).getBytes(StandardCharsets.UTF_8);
        player.getCurrentServer().ifPresent(conn -> conn.sendPluginMessage(MUTE_SYNC_CHANNEL, payload));
    }

    public void syncUnmuteToBackend(Player player) {
        byte[] payload = "UNMUTE".getBytes(StandardCharsets.UTF_8);
        player.getCurrentServer().ifPresent(conn -> conn.sendPluginMessage(MUTE_SYNC_CHANNEL, payload));
    }

    public Optional<Punishment> getCachedActiveMute(UUID uuid) {
        Punishment mute = activeMuteCache.get(uuid);
        if (mute == null) {
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        if (mute.isExpired(now)) {
            activeMuteCache.remove(uuid, mute);
            server.getPlayer(uuid).ifPresent(this::syncUnmuteToBackend);
            executor.execute(() -> {
                try {
                    repository.markExpired(mute.id(), now);
                    refreshActiveNameCaches();
                } catch (SQLException ex) {
                    logger.error("Fehler beim Markieren des abgelaufenen Mutes #{}", mute.id(), ex);
                }
            });
            return Optional.empty();
        }
        return Optional.of(mute);
    }

    public void evictPlayer(UUID uuid) {
        activeMuteCache.remove(uuid);
        buildModePlayers.remove(uuid);
    }

    public void clearBuildMode(UUID uuid) {
        buildModePlayers.remove(uuid);
    }

    public boolean toggleBuildMode(CommandSource actor, Player target) {
        UUID targetUuid = target.getUniqueId();
        boolean enabled;
        if (buildModePlayers.contains(targetUuid)) {
            buildModePlayers.remove(targetUuid);
            enabled = false;
        } else {
            buildModePlayers.add(targetUuid);
            enabled = true;
        }

        byte[] payload = (enabled ? "BUILD:ON" : "BUILD:OFF").getBytes(StandardCharsets.UTF_8);
        String serverName = target.getCurrentServer()
                .map(conn -> {
                    conn.sendPluginMessage(MUTE_SYNC_CHANNEL, payload);
                    return conn.getServerInfo().getName();
                })
                .orElse("Unknown");

        String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;
        discordBot.logBuildToggle(actorName, target.getUsername(), serverName, enabled);
        return enabled;
    }

    // -------------------------------------------------------------------------
    // Ban & Mute Execution
    // -------------------------------------------------------------------------

    public void banPlayerAsync(CommandSource actor, String targetInput, Integer reasonId, String reason, long durationMillis) {
        executor.execute(() -> executePunish(actor, targetInput, PunishmentType.BAN, reasonId, reason, durationMillis));
    }

    public void mutePlayerAsync(CommandSource actor, String targetInput, Integer reasonId, String reason, long durationMillis) {
        executor.execute(() -> executePunish(actor, targetInput, PunishmentType.MUTE, reasonId, reason, durationMillis));
    }

    public void kickPlayer(CommandSource actor, String targetInput, String reason) {
        Optional<Player> targetOpt = server.getPlayer(targetInput);
        if (targetOpt.isEmpty()) {
            actor.sendMessage(messages.error("Der Spieler '" + targetInput + "' ist derzeit nicht online."));
            return;
        }

        Player target = targetOpt.get();
        String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;

        if (actor instanceof Player p && p.getUniqueId().equals(target.getUniqueId())) {
            actor.sendMessage(messages.error("Du kannst dich nicht selbst kicken."));
            return;
        }

        if (actor instanceof Player actorPlayer && isTargetHigherRank(actorPlayer.getUniqueId(), target.getUniqueId())) {
            actor.sendMessage(messages.error("Du kannst " + target.getUsername() + " nicht kicken, da dieser Spieler einen höheren Rang hat als du."));
            return;
        }

        if (Permissions.has(target, Permissions.KICK_BYPASS) && !Permissions.has(actor, Permissions.KICK_BYPASS_OVERRIDE)) {
            actor.sendMessage(messages.error("Der Spieler " + target.getUsername() + " ist gegen Kicks geschützt."));
            return;
        }

        String finalReason = (reason == null || reason.isBlank()) ? "Kein Grund angegeben" : reason.trim();
        target.disconnect(messages.buildKickScreen(target.getUsername(), actorName, finalReason));

        notifyService.notifyKick(target.getUsername(), actorName, finalReason);
        discordBot.logKick(target.getUsername(), actorName, finalReason);

        if (actor instanceof Player staffPlayer && (!Permissions.has(staffPlayer, Permissions.NOTIFY) || !notifyService.isNotifyEnabled(staffPlayer.getUniqueId()))) {
            actor.sendMessage(messages.prefixed(
                    "<yellow>" + MessageService.escapeMiniMessage(target.getUsername()) + " <gray>wurde gekickt <dark_gray>[<#FF6B6B>"
                            + MessageService.escapeMiniMessage(finalReason) + "<dark_gray>]"
            ));
        }
    }

    private void executePunish(
            CommandSource actor,
            String targetInput,
            PunishmentType type,
            Integer reasonId,
            String reason,
            long durationMillis
    ) {
        Optional<PlayerProfile> resolvedOpt = playerResolver.resolve(targetInput);
        if (resolvedOpt.isEmpty()) {
            actor.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
            return;
        }

        PlayerProfile target = resolvedOpt.get();
        UUID actorUuid = actor instanceof Player p ? p.getUniqueId() : null;
        String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;

        // Selbststrafe verhindern (außer Konsole)
        if (actorUuid != null && actorUuid.equals(target.uuid())) {
            actor.sendMessage(messages.error("Du kannst dich nicht selbst bestrafen."));
            return;
        }

        // LuckPerms Rang-Hierarchie prüfen (funktioniert für Online- & Offline-Spieler)
        if (actorUuid != null && isTargetHigherRank(actorUuid, target.uuid())) {
            String actionLabel = type == PunishmentType.BAN ? "bannen" : "muten";
            actor.sendMessage(messages.error("Du kannst " + target.username() + " nicht " + actionLabel + ", da dieser Spieler einen höheren Rang hat als du."));
            return;
        }

        // Bypass-Permission prüfen (falls Spieler online ist)
        Optional<Player> onlineTarget = server.getPlayer(target.uuid());
        if (onlineTarget.isPresent()) {
            String bypassPerm = type == PunishmentType.BAN ? Permissions.BAN_BYPASS : Permissions.MUTE_BYPASS;
            String overridePerm = type == PunishmentType.BAN ? Permissions.BAN_BYPASS_OVERRIDE : Permissions.MUTE_BYPASS_OVERRIDE;
            if (Permissions.has(onlineTarget.get(), bypassPerm) && !Permissions.has(actor, overridePerm)) {
                actor.sendMessage(messages.error("Der Spieler " + target.username() + " ist gegen diese Strafe geschützt."));
                return;
            }
        }

        long now = System.currentTimeMillis();
        try {
            Optional<Punishment> existing = repository.findActivePunishment(target.uuid(), type, now);
            if (existing.isPresent()) {
                Punishment ex = existing.get();
                String label = type == PunishmentType.BAN ? "gebannt" : "gemutet";
                String shortenCmd = type == PunishmentType.BAN ? "/shorten ban" : "/shorten mute";
                actor.sendMessage(messages.prefixed(
                        "<red>" + MessageService.escapeMiniMessage(target.username()) + " ist bereits " + label
                                + " <dark_gray>(<gray>#" + ex.id() + "<dark_gray>, <#FF6B6B>" + MessageService.escapeMiniMessage(ex.reason())
                                + "<dark_gray>, <yellow>" + DurationUtil.formatRemaining(ex.expiresAt(), now)
                                + "<dark_gray>). <gray>Nutze <aqua>" + shortenCmd + " <gray>oder <aqua>"
                                + (type == PunishmentType.BAN ? "/unban" : "/unmute") + "<gray>."
                ));
                return;
            }

            Long expiresAt = durationMillis == DurationUtil.PERMANENT ? null : now + durationMillis;
            Punishment draft = new Punishment(
                    0L,
                    type,
                    target.uuid(),
                    target.username(),
                    actorUuid,
                    actorName,
                    reasonId,
                    reason,
                    durationMillis,
                    now,
                    expiresAt,
                    true,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
            );

            Punishment saved = repository.insertPunishment(draft);
            refreshActiveNameCaches();

            if (type == PunishmentType.BAN) {
                onlineTarget.ifPresent(player -> {
                    String verifyCode = null;
                    try {
                        verifyCode = repository.createOrRefreshVerifyCode(
                                player.getUniqueId(), player.getUsername(), 15L * 60_000L
                        );
                    } catch (SQLException ignored) {
                    }
                    player.disconnect(messages.buildBanScreen(saved, now, verifyCode));
                });
                notifyService.notifyBan(saved);
            } else {
                onlineTarget.ifPresent(player -> {
                    activeMuteCache.put(player.getUniqueId(), saved);
                    syncMuteToBackend(player, saved);
                    player.sendMessage(messages.buildMuteMessage(saved, now));
                });
                try {
                    ChatlogSnapshotResult snap = captureChatlogSnapshot(saved.id(), target.uuid(), target.username(), actorName);
                    discordBot.logChatlog(snap.snapshotId(), target.uuid(), target.username(), actorName + " (Auto-Mute #" + saved.id() + ")", snap.messages());
                } catch (SQLException ex) {
                    logger.warn("Konnte automatischen 24h-Chatlog für Mute #{} nicht speichern: {}", saved.id(), ex.getMessage());
                }
                notifyService.notifyMute(saved);
            }

            discordBot.logPunishmentCreated(saved);

            // Rückmeldung an ausführenden Staff, falls dieser kein /notify aktiv hat (sonst bekäme er es doppelt)
            if (actor instanceof Player staffPlayer && (!Permissions.has(staffPlayer, Permissions.NOTIFY) || !notifyService.isNotifyEnabled(staffPlayer.getUniqueId()))) {
                String verb = type == PunishmentType.BAN ? "gebannt" : "gemutet";
                actor.sendMessage(messages.prefixed(
                        "<green>" + MessageService.escapeMiniMessage(saved.targetName()) + " <gray>wurde erfolgreich " + verb
                                + " <dark_gray>[<#FF6B6B>" + MessageService.escapeMiniMessage(saved.reason())
                                + "<dark_gray>, <yellow>" + DurationUtil.formatDuration(saved.durationMillis())
                                + "<dark_gray>, <gray>#" + saved.id() + "<dark_gray>]"
                ));
            }
        } catch (SQLException ex) {
            logger.error("Datenbankfehler beim Erstellen von {} für {}", type, target.username(), ex);
            actor.sendMessage(messages.error("Datenbankfehler beim Speichern der Strafe. Bitte Konsole prüfen."));
        }
    }

    // -------------------------------------------------------------------------
    // Unban & Unmute
    // -------------------------------------------------------------------------

    public void removePunishmentAsync(CommandSource actor, PunishmentType type, String targetOrId, String removeReason) {
        executor.execute(() -> {
            String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;
            long now = System.currentTimeMillis();
            try {
                Optional<Punishment> activeOpt = findTargetActivePunishment(targetOrId, type, now);
                if (activeOpt.isEmpty()) {
                    String label = type == PunishmentType.BAN ? "aktiver Ban" : "aktiver Mute";
                    actor.sendMessage(messages.error("Es wurde kein " + label + " für '" + targetOrId + "' gefunden."));
                    return;
                }

                Punishment active = activeOpt.get();
                repository.markRemoved(active.id(), actorName, now, removeReason);
                Punishment removed = active.withRemoved(actorName, now, removeReason);

                if (type == PunishmentType.MUTE) {
                    activeMuteCache.remove(active.targetUuid());
                    server.getPlayer(active.targetUuid()).ifPresent(p -> {
                        syncUnmuteToBackend(p);
                        p.sendMessage(messages.prefixed("<green>Dein Chat-Ausschluss wurde aufgehoben."));
                    });
                    notifyService.notifyUnmute(removed, actorName);
                } else {
                    notifyService.notifyUnban(removed, actorName);
                }

                refreshActiveNameCaches();
                discordBot.logPunishmentRemoved(removed, actorName, removeReason);

                if (actor instanceof Player staffPlayer && (!Permissions.has(staffPlayer, Permissions.NOTIFY) || !notifyService.isNotifyEnabled(staffPlayer.getUniqueId()))) {
                    String verb = type == PunishmentType.BAN ? "entbannt" : "entmutet";
                    actor.sendMessage(messages.prefixed(
                            "<green>" + MessageService.escapeMiniMessage(removed.targetName())
                                    + " <gray>wurde erfolgreich " + verb + " <dark_gray>(<gray>#" + removed.id() + "<dark_gray>)"
                    ));
                }
            } catch (SQLException ex) {
                logger.error("Datenbankfehler beim Aufheben von {} für {}", type, targetOrId, ex);
                actor.sendMessage(messages.error("Datenbankfehler beim Aufheben der Strafe."));
            }
        });
    }

    // -------------------------------------------------------------------------
    // Shorten Ban & Mute
    // -------------------------------------------------------------------------

    public void shortenPunishmentAsync(CommandSource actor, PunishmentType type, String targetOrId, long newDurationMillis) {
        executor.execute(() -> {
            if (newDurationMillis == DurationUtil.PERMANENT || newDurationMillis <= 0L) {
                actor.sendMessage(messages.error("Bitte gib eine gültige, endliche neue Dauer an (z.B. 12h, 3d, 7d, 1M)."));
                return;
            }

            String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;
            long now = System.currentTimeMillis();

            try {
                Optional<Punishment> activeOpt = findTargetActivePunishment(targetOrId, type, now);
                if (activeOpt.isEmpty()) {
                    String label = type == PunishmentType.BAN ? "aktiver Ban" : "aktiver Mute";
                    actor.sendMessage(messages.error("Es wurde kein " + label + " für '" + targetOrId + "' gefunden."));
                    return;
                }

                Punishment active = activeOpt.get();
                long newExpiresAt = now + newDurationMillis;

                // Prüfen, ob die Strafe wirklich verkürzt wird (bei Permanent ist jede endliche Dauer kürzer)
                if (!active.isPermanent() && newExpiresAt >= active.expiresAt()) {
                    actor.sendMessage(messages.error(
                            "Die neue Dauer (" + DurationUtil.formatDuration(newDurationMillis)
                                    + ") ist nicht kürzer als die aktuelle Restzeit ("
                                    + DurationUtil.formatRemaining(active.expiresAt(), now) + ")."
                    ));
                    return;
                }

                String updatedReason = active.reason().contains("[VERKÜRZT]")
                        ? active.reason()
                        : active.reason() + " [VERKÜRZT]";

                repository.updateShortened(active.id(), updatedReason, newDurationMillis, newExpiresAt, actorName, now);
                Punishment updated = active.withShortened(updatedReason, newDurationMillis, newExpiresAt, actorName, now);

                if (type == PunishmentType.MUTE) {
                    server.getPlayer(updated.targetUuid()).ifPresent(p -> {
                        activeMuteCache.put(updated.targetUuid(), updated);
                        syncMuteToBackend(p, updated);
                        p.sendMessage(messages.prefixed(
                                "<yellow>Dein Mute wurde auf <#FF6B6B>" + DurationUtil.formatDuration(newDurationMillis) + " <yellow>verkürzt."
                        ));
                    });
                    notifyService.notifyShortenMute(updated, actorName);
                } else {
                    notifyService.notifyShortenBan(updated, actorName);
                }

                discordBot.logPunishmentShortened(updated, actorName);

                if (actor instanceof Player staffPlayer && (!Permissions.has(staffPlayer, Permissions.NOTIFY) || !notifyService.isNotifyEnabled(staffPlayer.getUniqueId()))) {
                    String noun = type == PunishmentType.BAN ? "Ban" : "Mute";
                    actor.sendMessage(messages.prefixed(
                            "<yellow>Der " + noun + " von <#FF6B6B>" + MessageService.escapeMiniMessage(updated.targetName())
                                    + " <yellow>wurde auf <#FF6B6B>" + DurationUtil.formatDuration(newDurationMillis)
                                    + " <yellow>verkürzt <dark_gray>(<gray>#" + updated.id() + "<dark_gray>)"
                    ));
                }
            } catch (SQLException ex) {
                logger.error("Datenbankfehler beim Verkürzen von {} für {}", type, targetOrId, ex);
                actor.sendMessage(messages.error("Datenbankfehler beim Verkürzen der Strafe."));
            }
        });
    }

    // -------------------------------------------------------------------------
    // Chatlogs (24h Snapshot & /chatlog Command)
    // -------------------------------------------------------------------------

    private record ChatlogSnapshotResult(long snapshotId, List<PunishmentRepository.ChatMessageRecord> messages) {
    }

    private ChatlogSnapshotResult captureChatlogSnapshot(
            Long punishmentId,
            UUID targetUuid,
            String targetName,
            String actorName
    ) throws SQLException {
        long now = System.currentTimeMillis();
        long since24h = now - 24L * 60L * 60L * 1000L;
        List<PunishmentRepository.ChatMessageRecord> recent = repository.findRecentChatMessages(targetUuid, since24h, 500);

        DataArray arr = DataArray.empty();
        for (PunishmentRepository.ChatMessageRecord msg : recent) {
            arr.add(DataObject.empty()
                    .put("server", msg.serverName())
                    .put("message", msg.message())
                    .put("createdAt", msg.createdAt()));
        }

        long snapshotId = repository.insertChatlogSnapshot(
                punishmentId,
                targetUuid,
                targetName,
                actorName,
                arr.toString(),
                recent.size(),
                now
        );

        // Alte Chat-Rohdaten (> 48h) nebenbei bereinigen
        try {
            repository.deleteOldChatMessages(now - 48L * 60L * 60L * 1000L);
        } catch (SQLException ignored) {
        }

        return new ChatlogSnapshotResult(snapshotId, recent);
    }

    public void createManualChatlogAsync(CommandSource actor, String targetInput) {
        executor.execute(() -> {
            Optional<PlayerProfile> resolvedOpt = playerResolver.resolve(targetInput);
            if (resolvedOpt.isEmpty()) {
                actor.sendMessage(messages.error("Spieler '" + targetInput + "' wurde nicht gefunden."));
                return;
            }

            PlayerProfile target = resolvedOpt.get();
            String actorName = actor instanceof Player p ? p.getUsername() : CONSOLE_ACTOR_NAME;

            try {
                ChatlogSnapshotResult result = captureChatlogSnapshot(null, target.uuid(), target.username(), actorName);
                discordBot.logChatlog(result.snapshotId(), target.uuid(), target.username(), actorName, result.messages());

                actor.sendMessage(messages.prefixed(
                        "<green>24h-Chatlog <yellow>#" + result.snapshotId() + " <green>für <aqua>"
                                + MessageService.escapeMiniMessage(target.username())
                                + " <green>erstellt <dark_gray>(<yellow>" + result.messages().size()
                                + " Nachrichten<dark_gray>) <green>und in Discord gespeichert."
                ));
            } catch (SQLException ex) {
                logger.error("Fehler beim Erstellen des Chatlogs für {}", target.username(), ex);
                actor.sendMessage(messages.error("Datenbankfehler beim Erstellen des Chatlogs."));
            }
        });
    }

    // -------------------------------------------------------------------------
    // Helper
    // -------------------------------------------------------------------------

    private Optional<Punishment> findTargetActivePunishment(String targetOrId, PunishmentType type, long now) throws SQLException {
        String trimmed = targetOrId.trim();
        if (trimmed.startsWith("#")) {
            try {
                long id = Long.parseLong(trimmed.substring(1));
                Optional<Punishment> byId = repository.findById(id);
                if (byId.isPresent() && byId.get().type() == type && byId.get().isCurrentlyActive(now)) {
                    return byId;
                }
                return Optional.empty();
            } catch (NumberFormatException ignored) {
                return Optional.empty();
            }
        }

        // Direkt über Namen in aktiven Strafen suchen
        Optional<Punishment> byName = repository.findActivePunishmentByName(trimmed, type, now);
        if (byName.isPresent()) {
            return byName;
        }

        // Fallback: UUID über PlayerResolver auflösen (z.B. nach Namensänderung)
        Optional<PlayerProfile> resolved = playerResolver.resolve(trimmed);
        if (resolved.isPresent()) {
            return repository.findActivePunishment(resolved.get().uuid(), type, now);
        }
        return Optional.empty();
    }

    /**
     * Prüft über LuckPerms, ob das Ziel eine höhere Gruppe (höheres Weight) als der Ausführende hat.
     * Funktioniert zuverlässig für Online- und Offline-Spieler.
     */
    private boolean isTargetHigherRank(UUID actorUuid, UUID targetUuid) {
        try {
            net.luckperms.api.LuckPerms lp = net.luckperms.api.LuckPermsProvider.get();
            int actorWeight = resolveLuckPermsWeight(lp, actorUuid);
            int targetWeight = resolveLuckPermsWeight(lp, targetUuid);
            return targetWeight > actorWeight;
        } catch (IllegalStateException | NoClassDefFoundError ex) {
            return false;
        } catch (Exception ex) {
            logger.warn("Fehler bei LuckPerms Rang-Hierarchie-Prüfung ({} -> {}): {}", actorUuid, targetUuid, ex.getMessage());
            return false;
        }
    }

    private int resolveLuckPermsWeight(net.luckperms.api.LuckPerms lp, UUID uuid) {
        net.luckperms.api.model.user.User user = lp.getUserManager().getUser(uuid);
        if (user == null) {
            user = lp.getUserManager().loadUser(uuid).join();
        }
        if (user == null) {
            return 0;
        }

        int maxWeight = 0;
        String primaryName = user.getPrimaryGroup();
        if (primaryName != null) {
            net.luckperms.api.model.group.Group primary = lp.getGroupManager().getGroup(primaryName);
            maxWeight = Math.max(maxWeight, extractGroupWeight(primaryName, primary));
        }

        for (net.luckperms.api.model.group.Group inherited : user.getInheritedGroups(user.getQueryOptions())) {
            maxWeight = Math.max(maxWeight, extractGroupWeight(inherited.getName(), inherited));
        }
        return maxWeight;
    }

    private static int extractGroupWeight(String groupName, net.luckperms.api.model.group.Group group) {
        if (group != null && group.getWeight().isPresent()) {
            return group.getWeight().getAsInt();
        }
        if (groupName == null) {
            return 0;
        }
        return switch (groupName.toLowerCase(Locale.ROOT)) {
            case "owner" -> 100;
            case "administrator", "admin" -> 99;
            case "seniordeveloper", "developer", "dev" -> 98;
            case "seniormoderator", "srmod" -> 97;
            case "moderator", "mod" -> 96;
            case "seniorcontent", "content" -> 95;
            case "supporter", "builder", "famous" -> 94;
            case "media", "creator" -> 93;
            case "monster+", "monsterplus" -> 92;
            case "monster" -> 91;
            default -> 0;
        };
    }
}

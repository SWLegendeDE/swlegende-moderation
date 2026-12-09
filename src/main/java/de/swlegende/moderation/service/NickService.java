package de.swlegende.moderation.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.util.Permissions;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.slf4j.Logger;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Verwaltet aktive Nick-Sessions, Mojang-Skin-/Cape-Auflösung, Team-Blacklist
 * und Backend-Synchronisation über den Plugin-Messaging-Channel.
 */
public class NickService {

    private static final Pattern VALID_MC_NAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final long PROFILE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L; // 6 Stunden
    private static final String NICK_PREFIX = "<gradient:#38BDF8:#7DD3FC>Nick</gradient> <dark_gray>»</dark_gray> ";

    private static final List<String> FALLBACK_SKIN_ACCOUNTS = List.of(
            "Lukas", "Jonas", "Finn", "Mika", "Leon", "Noah", "Elias", "Moritz",
            "Fabian", "Niklas", "Tobias", "Pascal", "Robin", "Sven", "Nils",
            "Henrik", "Linus", "Timo", "Florian", "Julian", "Matteo", "Emil",
            "Oskar", "Anton", "Klara", "Hannah", "Lea", "Mia", "Emma", "Sofie",
            "Max", "Paul", "Felix", "Ben", "Tim", "Jan", "Tom", "Erik",
            "David", "Daniel", "Simon", "Philipp", "Jakob", "Luca", "Nico", "Alex",
            "Marco", "Kevin", "Dennis", "Marcel", "Stefan", "Chris", "Patrick", "dominik",
            "Lena", "Laura", "Anna", "Lisa", "Sarah", "Marie", "Julia", "Nina"
    );

    private static final int RECENT_HISTORY_LIMIT = 45;

    public record NickSession(
            UUID realUuid,
            String realName,
            String nickName,
            UUID nickUuid,
            String fakeRankGroup,
            String skinTextures,
            String skinSignature,
            boolean rareCape,
            long nickedAt
    ) {
        public String displayRank() {
            return switch (fakeRankGroup) {
                case "monster+" -> "<gradient:#39ff14:#00e5ff>Monster+</gradient>";
                case "monster" -> "<gradient:#39ff14:#127500>Monster</gradient>";
                default -> "<#AAAAAA>Spieler";
            };
        }

        public String coloredNick() {
            return switch (fakeRankGroup) {
                case "monster+" -> "<aqua>" + nickName;
                case "monster" -> "<dark_green>" + nickName;
                default -> "<gray>" + nickName;
            };
        }
    }

    private record MojangProfile(
            UUID uuid,
            String exactName,
            String textures,
            String signature,
            boolean hasCape,
            long cachedAt
    ) {
        boolean isExpired(long now) {
            return (now - cachedAt) > PROFILE_CACHE_TTL_MS;
        }
    }

    private final ProxyServer server;
    private final ConfigManager config;
    private final MessageService messages;
    private final ExecutorService executor;
    private final Logger logger;
    private final HttpClient httpClient;

    private final Map<UUID, NickSession> activeSessions = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<String>> recentNicksPerPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> pendingToggles = ConcurrentHashMap.newKeySet();
    private final Map<String, MojangProfile> profileCache = new ConcurrentHashMap<>();

    public NickService(
            ProxyServer server,
            ConfigManager config,
            MessageService messages,
            ExecutorService executor,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.messages = messages;
        this.executor = executor;
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isNicked(UUID realUuid) {
        return activeSessions.containsKey(realUuid);
    }

    public Optional<NickSession> getSession(UUID realUuid) {
        return Optional.ofNullable(activeSessions.get(realUuid));
    }

    public Optional<NickSession> findByNickname(String nickname) {
        if (nickname == null || nickname.isBlank()) {
            return Optional.empty();
        }
        String needle = nickname.trim().toLowerCase(Locale.ROOT);
        for (NickSession session : activeSessions.values()) {
            if (session.nickName().toLowerCase(Locale.ROOT).equals(needle)) {
                return Optional.of(session);
            }
        }
        return Optional.empty();
    }

    public List<String> getActiveNicknames() {
        List<String> names = new ArrayList<>();
        for (NickSession session : activeSessions.values()) {
            names.add(session.nickName());
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    public void evict(UUID realUuid) {
        activeSessions.remove(realUuid);
        pendingToggles.remove(realUuid);
        recentNicksPerPlayer.remove(realUuid);
    }

    public void toggleNickAsync(Player player) {
        if (!config.isNickEnabled()) {
            player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Das Nick-System ist aktuell deaktiviert."));
            return;
        }
        if (isNicked(player.getUniqueId())) {
            unnickPlayer(player, true);
        } else {
            nickPlayerAsync(player);
        }
    }

    public void nickPlayerCustomAsync(Player player, String requestedName) {
        if (!config.isNickEnabled()) {
            player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Das Nick-System ist aktuell deaktiviert."));
            return;
        }
        String trimmed = requestedName == null ? "" : requestedName.trim();
        if (!VALID_MC_NAME.matcher(trimmed).matches()) {
            player.sendMessage(messages.parse(
                    NICK_PREFIX + "<#FF6B6B>Ungültiger Nickname! Erlaubt sind <yellow>3-16 Zeichen <gray>(Buchstaben, Zahlen, _)."
            ));
            return;
        }

        UUID uuid = player.getUniqueId();
        if (!pendingToggles.add(uuid)) {
            player.sendMessage(messages.parse(NICK_PREFIX + "<gray>Dein Nick wird bereits geladen, bitte kurz warten..."));
            return;
        }

        executor.execute(() -> {
            try {
                if (!player.isActive()) {
                    return;
                }

                String fakeRank = rollFakeRank();
                MojangProfile chosenProfile = fetchMojangProfile(trimmed);
                String chosenName = (chosenProfile != null && !chosenProfile.exactName().isEmpty())
                        ? chosenProfile.exactName()
                        : trimmed;

                // Falls der Wunschname kein existierender Mojang-Account ist, echten Skin aus Fallback-Pool laden
                if (chosenProfile == null || chosenProfile.textures().isEmpty() || chosenProfile.signature().isEmpty()) {
                    chosenProfile = fetchRandomSkinFromPool(FALLBACK_SKIN_ACCOUNTS);
                }

                UUID nickUuid = chosenProfile != null
                        ? chosenProfile.uuid()
                        : UUID.nameUUIDFromBytes(("Nick:" + chosenName).getBytes(StandardCharsets.UTF_8));
                String textures = chosenProfile != null ? chosenProfile.textures() : "";
                String signature = chosenProfile != null ? chosenProfile.signature() : "";
                boolean hasCape = chosenProfile != null && chosenProfile.hasCape();

                NickSession session = new NickSession(
                        uuid,
                        player.getUsername(),
                        chosenName,
                        nickUuid,
                        fakeRank,
                        textures,
                        signature,
                        hasCape,
                        System.currentTimeMillis()
                );

                activeSessions.put(uuid, session);
                recordRecentNick(uuid, chosenName);
                sendNickOnToBackend(player, session);

                player.sendMessage(messages.parse(
                        NICK_PREFIX + "<gray>Du bist nun genickt als " + session.coloredNick()
                                + " <dark_gray>[" + session.displayRank() + "<dark_gray>]"
                ));
            } catch (Exception ex) {
                logger.error("Fehler beim Custom-Nicken von {} als {}", player.getUsername(), trimmed, ex);
                player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Fehler beim Aktivieren des Nick-Modus."));
            } finally {
                pendingToggles.remove(uuid);
            }
        });
    }

    public void nickPlayerAsync(Player player) {
        if (!config.isNickEnabled()) {
            player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Das Nick-System ist aktuell deaktiviert."));
            return;
        }
        UUID uuid = player.getUniqueId();
        if (!pendingToggles.add(uuid)) {
            player.sendMessage(messages.parse(NICK_PREFIX + "<gray>Dein Nick wird bereits geladen, bitte kurz warten..."));
            return;
        }

        executor.execute(() -> {
            try {
                if (!player.isActive()) {
                    return;
                }

                boolean wantRareCape = ThreadLocalRandom.current().nextInt(100) < config.getNickRareCapeChance();
                String fakeRank = rollFakeRank();

                // Faire, komplett zufällige Namensauswahl aus dem großen Pool (mit Anti-Wiederholungs-Verlauf)
                List<String> normalCandidates = filterAvailableCandidates(config.getNicknames(), player, true);
                if (normalCandidates.isEmpty()) {
                    // Falls alle Namen kürzlich genutzt wurden, Verlauf zurücksetzen
                    recentNicksPerPlayer.remove(uuid);
                    normalCandidates = filterAvailableCandidates(config.getNicknames(), player, false);
                }
                List<String> rareCandidates = filterAvailableCandidates(config.getRareCapeNicknames(), player, true);
                if (rareCandidates.isEmpty()) {
                    rareCandidates = filterAvailableCandidates(config.getRareCapeNicknames(), player, false);
                }

                if (normalCandidates.isEmpty() && rareCandidates.isEmpty()) {
                    player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Es ist aktuell kein freier Nickname verfügbar."));
                    return;
                }

                String chosenName;
                MojangProfile chosenProfile = null;
                boolean gotRareCape = false;

                // Bei Rare-Cape-Treffer: 35% direkt ein Rare-Cape-Accountname, 65% normaler zufälliger Name + Rare-Cape-Skin!
                boolean useRareAccountName = wantRareCape && !rareCandidates.isEmpty()
                        && (normalCandidates.isEmpty() || ThreadLocalRandom.current().nextInt(100) < 35);

                if (useRareAccountName) {
                    chosenName = rareCandidates.get(ThreadLocalRandom.current().nextInt(rareCandidates.size()));
                    chosenProfile = fetchMojangProfile(chosenName);
                    if (chosenProfile != null && !chosenProfile.exactName().isEmpty()) {
                        chosenName = chosenProfile.exactName();
                    }
                    gotRareCape = true;
                } else {
                    List<String> source = !normalCandidates.isEmpty() ? normalCandidates : rareCandidates;
                    chosenName = source.get(ThreadLocalRandom.current().nextInt(source.size()));
                    if (wantRareCape && !rareCandidates.isEmpty()) {
                        // Zufälliger Name aus großem Pool + echtes seltenes Cape!
                        chosenProfile = fetchRandomSkinFromPool(rareCandidates);
                        gotRareCape = true;
                    } else {
                        // Zuerst echten Skin des gewählten Namens versuchen, sonst zufälligen echten Skin laden
                        chosenProfile = fetchMojangProfile(chosenName);
                        if (chosenProfile != null && !chosenProfile.exactName().isEmpty()) {
                            chosenName = chosenProfile.exactName();
                        }
                    }
                }

                if (chosenProfile == null || chosenProfile.textures().isEmpty() || chosenProfile.signature().isEmpty()) {
                    chosenProfile = fetchRandomSkinFromPool(FALLBACK_SKIN_ACCOUNTS);
                }

                UUID nickUuid = chosenProfile != null
                        ? chosenProfile.uuid()
                        : UUID.nameUUIDFromBytes(("Nick:" + chosenName).getBytes(StandardCharsets.UTF_8));
                String textures = chosenProfile != null ? chosenProfile.textures() : "";
                String signature = chosenProfile != null ? chosenProfile.signature() : "";

                NickSession session = new NickSession(
                        uuid,
                        player.getUsername(),
                        chosenName,
                        nickUuid,
                        fakeRank,
                        textures,
                        signature,
                        gotRareCape || (chosenProfile != null && chosenProfile.hasCape()),
                        System.currentTimeMillis()
                );

                activeSessions.put(uuid, session);
                recordRecentNick(uuid, chosenName);
                sendNickOnToBackend(player, session);

                player.sendMessage(messages.parse(
                        NICK_PREFIX + "<gray>Du bist nun genickt als " + session.coloredNick()
                                + " <dark_gray>[" + session.displayRank() + "<dark_gray>]"
                ));
            } catch (Exception ex) {
                logger.error("Fehler beim Nicken von {}", player.getUsername(), ex);
                player.sendMessage(messages.parse(NICK_PREFIX + "<#FF6B6B>Fehler beim Aktivieren des Nick-Modus."));
            } finally {
                pendingToggles.remove(uuid);
            }
        });
    }

    private MojangProfile fetchRandomSkinFromPool(List<String> pool) {
        if (pool == null || pool.isEmpty()) {
            return null;
        }
        List<String> shuffled = new ArrayList<>(pool);
        Collections.shuffle(shuffled, ThreadLocalRandom.current());
        for (int i = 0; i < Math.min(shuffled.size(), 6); i++) {
            MojangProfile profile = fetchMojangProfile(shuffled.get(i));
            if (profile != null && !profile.textures().isEmpty() && !profile.signature().isEmpty()) {
                return profile;
            }
        }
        return null;
    }

    private void recordRecentNick(UUID playerUuid, String nickName) {
        Deque<String> history = recentNicksPerPlayer.computeIfAbsent(playerUuid, k -> new ArrayDeque<>());
        synchronized (history) {
            String lower = nickName.toLowerCase(Locale.ROOT);
            history.remove(lower);
            history.addLast(lower);
            while (history.size() > RECENT_HISTORY_LIMIT) {
                history.removeFirst();
            }
        }
    }

    public void unnickPlayer(Player player, boolean notify) {
        NickSession removed = activeSessions.remove(player.getUniqueId());
        if (removed == null) {
            if (notify) {
                player.sendMessage(messages.parse(NICK_PREFIX + "<gray>Du bist aktuell nicht genickt."));
            }
            return;
        }
        sendNickOffToBackend(player);
        if (notify) {
            player.sendMessage(messages.parse(
                    NICK_PREFIX + "<gray>Dein Nickname <aqua>" + MessageService.escapeMiniMessage(removed.nickName())
                            + " <gray>wurde <#FF6B6B>deaktiviert<gray>."
            ));
        }
    }

    public void syncNickStateToBackend(Player player) {
        boolean canUse = config.isNickEnabled() && Permissions.canUseNick(player);
        sendBackendPayload(player, canUse ? "NICK:PERM:1" : "NICK:PERM:0");

        NickSession session = activeSessions.get(player.getUniqueId());
        if (session != null) {
            sendNickOnToBackend(player, session);
        }
    }

    private void sendNickOnToBackend(Player player, NickSession session) {
        String payload = "NICK:ON|"
                + session.nickName() + "|"
                + session.nickUuid() + "|"
                + session.fakeRankGroup() + "|"
                + session.skinTextures() + "|"
                + session.skinSignature();
        sendBackendPayload(player, payload);
    }

    private void sendNickOffToBackend(Player player) {
        sendBackendPayload(player, "NICK:OFF");
    }

    private void sendBackendPayload(Player player, String payload) {
        player.getCurrentServer().ifPresent(conn -> {
            try {
                conn.sendPluginMessage(ModerationService.MUTE_SYNC_CHANNEL, payload.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ex) {
                logger.warn("Konnte Nick-Sync nicht an Backend senden für {}: {}", player.getUsername(), ex.getMessage());
            }
        });
    }

    private String rollFakeRank() {
        int monsterPlusChance = config.getNickMonsterPlusRankChance();
        int monsterChance = config.getNickMonsterRankChance();
        int roll = ThreadLocalRandom.current().nextInt(100);
        if (roll < monsterPlusChance) {
            return "monster+";
        }
        if (roll < monsterPlusChance + monsterChance) {
            return "monster";
        }
        return "default";
    }

    private List<String> filterAvailableCandidates(List<String> pool, Player requester, boolean excludeRecent) {
        Set<String> blocked = new HashSet<>(config.getNickTeamBlacklist());
        blocked.add(requester.getUsername().toLowerCase(Locale.ROOT));
        for (Player online : server.getAllPlayers()) {
            blocked.add(online.getUsername().toLowerCase(Locale.ROOT));
        }
        for (NickSession active : activeSessions.values()) {
            blocked.add(active.nickName().toLowerCase(Locale.ROOT));
        }
        if (excludeRecent) {
            Deque<String> recent = recentNicksPerPlayer.get(requester.getUniqueId());
            if (recent != null) {
                synchronized (recent) {
                    blocked.addAll(recent);
                }
            }
        }

        List<String> valid = new ArrayList<>();
        for (String raw : pool) {
            if (raw == null) {
                continue;
            }
            String trimmed = raw.trim();
            if (!VALID_MC_NAME.matcher(trimmed).matches()) {
                continue;
            }
            if (!blocked.contains(trimmed.toLowerCase(Locale.ROOT))) {
                valid.add(trimmed);
            }
        }
        return valid;
    }

    private MojangProfile fetchMojangProfile(String username) {
        String key = username.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        MojangProfile cached = profileCache.get(key);
        if (cached != null && !cached.isExpired(now)) {
            return cached;
        }

        try {
            String encoded = URLEncoder.encode(username, StandardCharsets.UTF_8);
            HttpRequest uuidReq = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + encoded))
                    .header("User-Agent", "SWLegende-Nick/1.0")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> uuidResp = httpClient.send(uuidReq, HttpResponse.BodyHandlers.ofString());
            if (uuidResp.statusCode() != 200 || uuidResp.body() == null || uuidResp.body().isBlank()) {
                return null;
            }

            DataObject uuidJson = DataObject.fromJson(uuidResp.body());
            String rawId = uuidJson.getString("id", "");
            String exactName = uuidJson.getString("name", username);
            if (rawId.length() != 32) {
                return null;
            }
            UUID uuid = parseUndashedUuid(rawId);

            HttpRequest sessionReq = HttpRequest.newBuilder()
                    .uri(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + rawId + "?unsigned=false"))
                    .header("User-Agent", "SWLegende-Nick/1.0")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> sessionResp = httpClient.send(sessionReq, HttpResponse.BodyHandlers.ofString());
            if (sessionResp.statusCode() != 200 || sessionResp.body() == null || sessionResp.body().isBlank()) {
                return null;
            }

            DataObject sessionJson = DataObject.fromJson(sessionResp.body());
            DataArray props = sessionJson.getArray("properties");
            String textures = "";
            String signature = "";
            boolean hasCape = false;
            for (int i = 0; i < props.length(); i++) {
                DataObject prop = props.getObject(i);
                if ("textures".equals(prop.getString("name", ""))) {
                    textures = prop.getString("value", "");
                    signature = prop.getString("signature", "");
                    if (!textures.isEmpty()) {
                        try {
                            String decoded = new String(Base64.getDecoder().decode(textures), StandardCharsets.UTF_8);
                            hasCape = decoded.contains("\"CAPE\"");
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    break;
                }
            }

            if (textures.isEmpty() || signature.isEmpty()) {
                return null;
            }

            MojangProfile profile = new MojangProfile(uuid, exactName, textures, signature, hasCape, now);
            profileCache.put(key, profile);
            profileCache.put(exactName.toLowerCase(Locale.ROOT), profile);
            return profile;
        } catch (Exception ex) {
            logger.debug("Mojang-Profil für '{}' konnte nicht geladen werden: {}", username, ex.getMessage());
            return null;
        }
    }

    private static UUID parseUndashedUuid(String raw) {
        String dashed = raw.substring(0, 8) + "-"
                + raw.substring(8, 12) + "-"
                + raw.substring(12, 16) + "-"
                + raw.substring(16, 20) + "-"
                + raw.substring(20, 32);
        return UUID.fromString(dashed);
    }
}

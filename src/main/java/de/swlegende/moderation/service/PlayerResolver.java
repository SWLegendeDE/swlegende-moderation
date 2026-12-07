package de.swlegende.moderation.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.model.PlayerProfile;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.slf4j.Logger;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Löst Spielernamen zuverlässig auf: Online-Spieler -> Lokale Datenbank -> Mojang API.
 */
public class PlayerResolver {

    private final ProxyServer server;
    private final PunishmentRepository repository;
    private final Logger logger;
    private final HttpClient httpClient;

    public PlayerResolver(ProxyServer server, PunishmentRepository repository, Logger logger) {
        this.server = server;
        this.repository = repository;
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * Löst einen Spielernamen (oder eine UUID) auf. Sollte auf einem Async-Thread aufgerufen werden.
     */
    public Optional<PlayerProfile> resolve(String input) {
        if (input == null || input.isBlank()) {
            return Optional.empty();
        }
        String trimmed = input.trim();

        // 1. UUID direkt übergeben?
        try {
            UUID uuid = UUID.fromString(trimmed);
            Optional<Player> online = server.getPlayer(uuid);
            if (online.isPresent()) {
                return Optional.of(new PlayerProfile(online.get().getUniqueId(), online.get().getUsername()));
            }
            Optional<PlayerProfile> dbProfile = repository.findPlayerByUuid(uuid);
            if (dbProfile.isPresent()) {
                return dbProfile;
            }
        } catch (IllegalArgumentException | SQLException ignored) {
        }

        // 2. Online auf dem Proxy?
        Optional<Player> online = server.getPlayer(trimmed);
        if (online.isPresent()) {
            return Optional.of(new PlayerProfile(online.get().getUniqueId(), online.get().getUsername()));
        }

        // 3. Bereits in der Datenbank bekannt?
        try {
            Optional<PlayerProfile> fromDb = repository.findPlayerByName(trimmed);
            if (fromDb.isPresent()) {
                return fromDb;
            }
        } catch (SQLException ex) {
            logger.error("Fehler bei DB-Spielersuche für '{}'", trimmed, ex);
        }

        // 4. Mojang API abfragen (für Spieler, die noch nie auf dem Proxy waren)
        Optional<PlayerProfile> fromMojang = fetchFromMojang(trimmed);
        fromMojang.ifPresent(profile -> {
            try {
                repository.upsertPlayer(profile.uuid(), profile.username(), null, 0L);
            } catch (SQLException ignored) {
            }
        });
        return fromMojang;
    }

    private Optional<PlayerProfile> fetchFromMojang(String username) {
        try {
            String encoded = URLEncoder.encode(username, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + encoded))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body() == null || response.body().isBlank()) {
                return Optional.empty();
            }

            DataObject json = DataObject.fromJson(response.body());
            if (!json.hasKey("id") || !json.hasKey("name")) {
                return Optional.empty();
            }
            String rawId = json.getString("id");
            String exactName = json.getString("name");
            UUID uuid = parseUndashedUuid(rawId);
            return Optional.of(new PlayerProfile(uuid, exactName));
        } catch (Exception ex) {
            logger.warn("Mojang-API-Lookup für '{}' fehlgeschlagen: {}", username, ex.getMessage());
            return Optional.empty();
        }
    }

    public static UUID parseUndashedUuid(String raw) {
        String dashed = raw.replaceFirst(
                "(\\p{XDigit}{8})(\\p{XDigit}{4})(\\p{XDigit}{4})(\\p{XDigit}{4})(\\p{XDigit}+)",
                "$1-$2-$3-$4-$5"
        );
        return UUID.fromString(dashed);
    }
}

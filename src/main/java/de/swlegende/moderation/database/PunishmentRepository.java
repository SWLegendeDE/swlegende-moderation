package de.swlegende.moderation.database;

import de.swlegende.moderation.model.PlayerProfile;
import de.swlegende.moderation.model.PlayerReport;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.model.PunishmentType;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Datenzugriffsschicht für Spieler, Strafen (Bans/Mutes) und Team-Notify-Einstellungen.
 */
public class PunishmentRepository {

    private final DatabaseManager db;

    public PunishmentRepository(DatabaseManager db) {
        this.db = db;
    }

    // -------------------------------------------------------------------------
    // Players
    // -------------------------------------------------------------------------

    public void upsertPlayer(UUID uuid, String username, String ip, long lastSeen) throws SQLException {
        String sql = db.isSqlite()
                ? """
                  INSERT INTO moderation_players (uuid, username, last_ip, last_seen)
                  VALUES (?, ?, ?, ?)
                  ON CONFLICT(uuid) DO UPDATE SET
                      username = excluded.username,
                      last_ip = excluded.last_ip,
                      last_seen = excluded.last_seen
                  """
                : """
                  INSERT INTO moderation_players (uuid, username, last_ip, last_seen)
                  VALUES (?, ?, ?, ?)
                  ON DUPLICATE KEY UPDATE
                      username = VALUES(username),
                      last_ip = VALUES(last_ip),
                      last_seen = VALUES(last_seen)
                  """;

        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, username);
            ps.setString(3, ip);
            ps.setLong(4, lastSeen);
            ps.executeUpdate();
        }
    }

    public Optional<PlayerProfile> findPlayerByName(String username) throws SQLException {
        String sql = "SELECT uuid, username FROM moderation_players WHERE LOWER(username) = LOWER(?) ORDER BY last_seen DESC LIMIT 1";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new PlayerProfile(
                            UUID.fromString(rs.getString("uuid")),
                            rs.getString("username")
                    ));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<PlayerProfile> findPlayerByUuid(UUID uuid) throws SQLException {
        String sql = "SELECT uuid, username FROM moderation_players WHERE uuid = ? LIMIT 1";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new PlayerProfile(
                            UUID.fromString(rs.getString("uuid")),
                            rs.getString("username")
                    ));
                }
            }
        }
        return Optional.empty();
    }

    // -------------------------------------------------------------------------
    // Punishments
    // -------------------------------------------------------------------------

    public Punishment insertPunishment(Punishment p) throws SQLException {
        String sql = """
                INSERT INTO moderation_punishments (
                    type, target_uuid, target_name, actor_uuid, actor_name,
                    reason_id, reason, duration_millis, created_at, expires_at,
                    active, discord_thread_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                """;

        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, p.type().name());
            ps.setString(2, p.targetUuid().toString());
            ps.setString(3, p.targetName());
            if (p.actorUuid() != null) {
                ps.setString(4, p.actorUuid().toString());
            } else {
                ps.setNull(4, Types.VARCHAR);
            }
            ps.setString(5, p.actorName());
            if (p.reasonId() != null) {
                ps.setInt(6, p.reasonId());
            } else {
                ps.setNull(6, Types.INTEGER);
            }
            ps.setString(7, p.reason());
            ps.setLong(8, p.durationMillis());
            ps.setLong(9, p.createdAt());
            if (p.expiresAt() != null) {
                ps.setLong(10, p.expiresAt());
            } else {
                ps.setNull(10, Types.BIGINT);
            }
            if (p.discordThreadId() != null) {
                ps.setString(11, p.discordThreadId());
            } else {
                ps.setNull(11, Types.VARCHAR);
            }

            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return p.withId(keys.getLong(1));
                }
            }
        }
        throw new SQLException("Konnte keine generierte Punishment-ID aus der Datenbank lesen.");
    }

    public Optional<Punishment> findById(long id) throws SQLException {
        String sql = "SELECT * FROM moderation_punishments WHERE id = ? LIMIT 1";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<Punishment> findActivePunishment(UUID targetUuid, PunishmentType type, long nowMillis) throws SQLException {
        String sql = """
                SELECT * FROM moderation_punishments
                WHERE target_uuid = ? AND type = ? AND active = 1
                ORDER BY id DESC
                LIMIT 1
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, targetUuid.toString());
            ps.setString(2, type.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Punishment punishment = mapRow(rs);
                    if (punishment.isExpired(nowMillis)) {
                        markExpired(punishment.id(), nowMillis);
                        return Optional.empty();
                    }
                    return Optional.of(punishment);
                }
            }
        }
        return Optional.empty();
    }

    public Optional<Punishment> findActivePunishmentByName(String targetName, PunishmentType type, long nowMillis) throws SQLException {
        String sql = """
                SELECT * FROM moderation_punishments
                WHERE LOWER(target_name) = LOWER(?) AND type = ? AND active = 1
                ORDER BY id DESC
                LIMIT 1
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, targetName);
            ps.setString(2, type.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Punishment punishment = mapRow(rs);
                    if (punishment.isExpired(nowMillis)) {
                        markExpired(punishment.id(), nowMillis);
                        return Optional.empty();
                    }
                    return Optional.of(punishment);
                }
            }
        }
        return Optional.empty();
    }

    public List<Punishment> findHistory(UUID targetUuid, int limit) throws SQLException {
        String sql = """
                SELECT * FROM moderation_punishments
                WHERE target_uuid = ?
                ORDER BY id DESC
                LIMIT ?
                """;
        List<Punishment> results = new ArrayList<>();
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, targetUuid.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapRow(rs));
                }
            }
        }
        return results;
    }

    public List<String> findActiveTargetNames(PunishmentType type, long nowMillis) throws SQLException {
        String sql = """
                SELECT DISTINCT target_name FROM moderation_punishments
                WHERE type = ? AND active = 1 AND (expires_at IS NULL OR expires_at = -1 OR expires_at > ?)
                ORDER BY target_name ASC
                LIMIT 100
                """;
        List<String> names = new ArrayList<>();
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, type.name());
            ps.setLong(2, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString("target_name"));
                }
            }
        }
        return names;
    }

    public void markRemoved(long id, String actorName, long removedAt, String reason) throws SQLException {
        String sql = """
                UPDATE moderation_punishments
                SET active = 0, removed_by = ?, removed_at = ?, removed_reason = ?
                WHERE id = ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, actorName);
            ps.setLong(2, removedAt);
            if (reason != null && !reason.isBlank()) {
                ps.setString(3, reason);
            } else {
                ps.setNull(3, Types.VARCHAR);
            }
            ps.setLong(4, id);
            ps.executeUpdate();
        }
    }

    public void markExpired(long id, long expiredAt) throws SQLException {
        String sql = """
                UPDATE moderation_punishments
                SET active = 0, removed_by = 'System (Abgelaufen)', removed_at = ?
                WHERE id = ? AND active = 1
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, expiredAt);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    public void updateShortened(long id, String newReason, long newDurationMillis, long newExpiresAt, String actorName, long shortenedAt) throws SQLException {
        String sql = """
                UPDATE moderation_punishments
                SET reason = ?, duration_millis = ?, expires_at = ?, shortened_by = ?, shortened_at = ?
                WHERE id = ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newReason);
            ps.setLong(2, newDurationMillis);
            ps.setLong(3, newExpiresAt);
            ps.setString(4, actorName);
            ps.setLong(5, shortenedAt);
            ps.setLong(6, id);
            ps.executeUpdate();
        }
    }

    public void updateDiscordThreadId(long id, String threadId) throws SQLException {
        String sql = "UPDATE moderation_punishments SET discord_thread_id = ? WHERE id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, threadId);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    // -------------------------------------------------------------------------
    // Notify Settings
    // -------------------------------------------------------------------------

    public Optional<Boolean> getNotifySetting(UUID uuid) throws SQLException {
        String sql = "SELECT notify_enabled FROM moderation_notify_settings WHERE uuid = ? LIMIT 1";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(rs.getInt("notify_enabled") != 0);
                }
            }
        }
        return Optional.empty();
    }

    public void setNotifySetting(UUID uuid, boolean enabled) throws SQLException {
        String sql = db.isSqlite()
                ? """
                  INSERT INTO moderation_notify_settings (uuid, notify_enabled)
                  VALUES (?, ?)
                  ON CONFLICT(uuid) DO UPDATE SET notify_enabled = excluded.notify_enabled
                  """
                : """
                  INSERT INTO moderation_notify_settings (uuid, notify_enabled)
                  VALUES (?, ?)
                  ON DUPLICATE KEY UPDATE notify_enabled = VALUES(notify_enabled)
                  """;

        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, enabled ? 1 : 0);
            ps.executeUpdate();
        }
    }

    // -------------------------------------------------------------------------
    // Web Account Verification Codes (/verify & Ban-Screen)
    // -------------------------------------------------------------------------

    public String createOrRefreshVerifyCode(UUID uuid, String username, long ttlMillis) throws SQLException {
        long now = System.currentTimeMillis();
        // Abgelaufene oder alte Codes dieses Spielers entfernen
        try (Connection conn = db.getConnection()) {
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM moderation_verify_codes WHERE uuid = ? OR expires_at < ?")) {
                del.setString(1, uuid.toString());
                del.setLong(2, now);
                del.executeUpdate();
            }

            java.security.SecureRandom rng = new java.security.SecureRandom();
            String code = String.format("%06d", rng.nextInt(1_000_000));
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO moderation_verify_codes (code, uuid, username, expires_at) VALUES (?, ?, ?, ?)")) {
                ins.setString(1, code);
                ins.setString(2, uuid.toString());
                ins.setString(3, username);
                ins.setLong(4, now + ttlMillis);
                ins.executeUpdate();
            }
            return code;
        }
    }

    public String createPackToken(UUID uuid, String username, String ip, long ttlMillis) throws SQLException {
        long now = System.currentTimeMillis();
        byte[] bytes = new byte[16];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        String token = sb.toString();

        try (Connection conn = db.getConnection()) {
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM moderation_pack_tokens WHERE expires_at < ? OR used = 1")) {
                del.setLong(1, now);
                del.executeUpdate();
            }
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO moderation_pack_tokens (token, player_uuid, player_name, player_ip, expires_at, used) VALUES (?, ?, ?, ?, ?, 0)")) {
                ins.setString(1, token);
                ins.setString(2, uuid.toString());
                ins.setString(3, username);
                ins.setString(4, ip != null ? ip : "");
                ins.setLong(5, now + ttlMillis);
                ins.executeUpdate();
            }
        }
        return token;
    }

    // -------------------------------------------------------------------------
    // Web Appeal Actions Queue (Web-Dashboard -> Velocity Live-Sync)
    // -------------------------------------------------------------------------

    public record WebAction(long id, String actionType, long punishmentId, String actorName, Long newDurationMillis, String note) {
    }

    public List<WebAction> findPendingWebActions() throws SQLException {
        String sql = "SELECT id, action_type, punishment_id, actor_name, new_duration_millis, note FROM moderation_web_actions WHERE processed = 0 ORDER BY id ASC LIMIT 25";
        List<WebAction> list = new ArrayList<>();
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long dur = rs.getLong("new_duration_millis");
                Long newDuration = rs.wasNull() ? null : dur;
                list.add(new WebAction(
                        rs.getLong("id"),
                        rs.getString("action_type"),
                        rs.getLong("punishment_id"),
                        rs.getString("actor_name"),
                        newDuration,
                        rs.getString("note")
                ));
            }
        }
        return list;
    }

    public void markWebActionProcessed(long actionId) throws SQLException {
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement("UPDATE moderation_web_actions SET processed = 1 WHERE id = ?")) {
            ps.setLong(1, actionId);
            ps.executeUpdate();
        }
    }

    public void updateAppealDiscordMessageId(long appealId, String messageId) throws SQLException {
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement("UPDATE moderation_appeals SET discord_message_id = ? WHERE id = ?")) {
            ps.setString(1, messageId);
            ps.setLong(2, appealId);
            ps.executeUpdate();
        }
    }

    public Optional<String> findAppealDiscordMessageId(long appealId) throws SQLException {
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement("SELECT discord_message_id FROM moderation_appeals WHERE id = ? LIMIT 1")) {
            ps.setLong(1, appealId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String msgId = rs.getString("discord_message_id");
                    if (msgId != null && !msgId.isBlank()) {
                        return Optional.of(msgId);
                    }
                }
            }
        }
        return Optional.empty();
    }

    // -------------------------------------------------------------------------
    // Chatlogs (24h Chat-Verlauf & Snapshots)
    // -------------------------------------------------------------------------

    public record ChatMessageRecord(String serverName, String message, long createdAt) {
    }

    public void insertChatMessage(UUID uuid, String username, String serverName, String message, long createdAt) throws SQLException {
        String sql = """
                INSERT INTO moderation_chat_messages (player_uuid, player_name, server_name, message, created_at)
                VALUES (?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, username);
            ps.setString(3, serverName != null ? serverName : "Lobby");
            ps.setString(4, message);
            ps.setLong(5, createdAt);
            ps.executeUpdate();
        }
    }

    public void deleteOldChatMessages(long cutoffMillis) throws SQLException {
        String sql = "DELETE FROM moderation_chat_messages WHERE created_at < ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, cutoffMillis);
            ps.executeUpdate();
        }
    }

    public List<ChatMessageRecord> findRecentChatMessages(UUID uuid, long sinceMillis, int limit) throws SQLException {
        String sql = """
                SELECT server_name, message, created_at
                FROM moderation_chat_messages
                WHERE player_uuid = ? AND created_at >= ?
                ORDER BY created_at DESC
                LIMIT ?
                """;
        List<ChatMessageRecord> reversed = new ArrayList<>();
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, sinceMillis);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    reversed.add(new ChatMessageRecord(
                            rs.getString("server_name"),
                            rs.getString("message"),
                            rs.getLong("created_at")
                    ));
                }
            }
        }
        // Chronologisch (älteste zuerst) zurückgeben
        List<ChatMessageRecord> chronological = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            chronological.add(reversed.get(i));
        }
        return chronological;
    }

    public long insertChatlogSnapshot(
            Long punishmentId,
            UUID uuid,
            String username,
            String createdBy,
            String messagesJson,
            int messageCount,
            long createdAt
    ) throws SQLException {
        String sql = """
                INSERT INTO moderation_chatlog_snapshots (
                    punishment_id, player_uuid, player_name, created_by, messages_json, message_count, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            if (punishmentId != null) {
                ps.setLong(1, punishmentId);
            } else {
                ps.setNull(1, Types.BIGINT);
            }
            ps.setString(2, uuid.toString());
            ps.setString(3, username);
            ps.setString(4, createdBy);
            ps.setString(5, messagesJson);
            ps.setInt(6, messageCount);
            ps.setLong(7, createdAt);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        return 0L;
    }

    // -------------------------------------------------------------------------
    // Player Stats (Bananen / Coins & Playtime)
    // -------------------------------------------------------------------------

    public record PlayerStats(UUID uuid, String username, long bananas, long playtimeSeconds) {
    }

    public PlayerStats getOrCreatePlayerStats(UUID uuid, String username) throws SQLException {
        long now = System.currentTimeMillis();
        String insertSql = db.isSqlite()
                ? "INSERT OR IGNORE INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at) VALUES (?, ?, 0, 0, ?)"
                : "INSERT IGNORE INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at) VALUES (?, ?, 0, 0, ?)";
        try (Connection conn = db.getConnection()) {
            try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                ins.setString(1, uuid.toString());
                ins.setString(2, username);
                ins.setLong(3, now);
                ins.executeUpdate();
            }
            try (PreparedStatement sel = conn.prepareStatement(
                    "SELECT username, bananas, playtime_seconds FROM swlegende_player_stats WHERE uuid = ? LIMIT 1")) {
                sel.setString(1, uuid.toString());
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        return new PlayerStats(uuid, rs.getString("username"), rs.getLong("bananas"), rs.getLong("playtime_seconds"));
                    }
                }
            }
        }
        return new PlayerStats(uuid, username, 0L, 0L);
    }

    public long setBananas(UUID uuid, String username, long amount) throws SQLException {
        long clamped = Math.max(0L, amount);
        long now = System.currentTimeMillis();
        String sql = db.isSqlite()
                ? """
                  INSERT INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at)
                  VALUES (?, ?, ?, 0, ?)
                  ON CONFLICT(uuid) DO UPDATE SET username = excluded.username, bananas = excluded.bananas, updated_at = excluded.updated_at
                  """
                : """
                  INSERT INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at)
                  VALUES (?, ?, ?, 0, ?)
                  ON DUPLICATE KEY UPDATE username = VALUES(username), bananas = VALUES(bananas), updated_at = VALUES(updated_at)
                  """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, username);
            ps.setLong(3, clamped);
            ps.setLong(4, now);
            ps.executeUpdate();
        }
        return clamped;
    }

    public long addBananas(UUID uuid, String username, long delta) throws SQLException {
        PlayerStats current = getOrCreatePlayerStats(uuid, username);
        long updated = Math.max(0L, current.bananas() + delta);
        return setBananas(uuid, username, updated);
    }

    public long addPlaytimeSeconds(UUID uuid, String username, long deltaSeconds) throws SQLException {
        if (deltaSeconds <= 0L) {
            return getOrCreatePlayerStats(uuid, username).playtimeSeconds();
        }
        long now = System.currentTimeMillis();
        String sql = db.isSqlite()
                ? """
                  INSERT INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at)
                  VALUES (?, ?, 0, ?, ?)
                  ON CONFLICT(uuid) DO UPDATE SET username = excluded.username, playtime_seconds = playtime_seconds + excluded.playtime_seconds, updated_at = excluded.updated_at
                  """
                : """
                  INSERT INTO swlegende_player_stats (uuid, username, bananas, playtime_seconds, updated_at)
                  VALUES (?, ?, 0, ?, ?)
                  ON DUPLICATE KEY UPDATE username = VALUES(username), playtime_seconds = playtime_seconds + VALUES(playtime_seconds), updated_at = VALUES(updated_at)
                  """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, username);
            ps.setLong(3, deltaSeconds);
            ps.setLong(4, now);
            ps.executeUpdate();
        }
        return getOrCreatePlayerStats(uuid, username).playtimeSeconds();
    }

    // -------------------------------------------------------------------------
    // Reports
    // -------------------------------------------------------------------------

    public PlayerReport insertReport(
            UUID targetUuid,
            String targetName,
            UUID reporterUuid,
            String reporterName,
            String reason,
            String serverName,
            long now
    ) throws SQLException {
        return insertReport(targetUuid, targetName, reporterUuid, reporterName, reason, serverName, now, targetName, null, null, null);
    }

    public PlayerReport insertReport(
            UUID targetUuid,
            String targetName,
            UUID reporterUuid,
            String reporterName,
            String reason,
            String serverName,
            long now,
            String evidenceName,
            String evidenceSkinUrl,
            String evidenceSkinModel,
            String evidenceSkinPng
    ) throws SQLException {
        String sql = """
                INSERT INTO moderation_reports (
                    target_uuid, target_name, reporter_uuid, reporter_name,
                    reason, server_name, status, created_at, updated_at,
                    evidence_name, evidence_skin_url, evidence_skin_model, evidence_skin_png
                ) VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, targetUuid.toString());
            ps.setString(2, targetName);
            ps.setString(3, reporterUuid.toString());
            ps.setString(4, reporterName);
            ps.setString(5, reason);
            ps.setString(6, serverName);
            ps.setLong(7, now);
            ps.setLong(8, now);
            ps.setString(9, evidenceName);
            ps.setString(10, evidenceSkinUrl);
            ps.setString(11, evidenceSkinModel);
            ps.setString(12, evidenceSkinPng);
            ps.executeUpdate();
            long id = 0L;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    id = keys.getLong(1);
                }
            }
            return new PlayerReport(
                    id, targetUuid, targetName, reporterUuid, reporterName,
                    reason, serverName, "OPEN", null, null, null, null,
                    null, null, now, now,
                    evidenceName, evidenceSkinUrl, evidenceSkinModel, evidenceSkinPng
            );
        }
    }

    public Optional<PlayerReport> findReportById(long reportId) throws SQLException {
        String sql = "SELECT * FROM moderation_reports WHERE id = ? LIMIT 1";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, reportId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapReportRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public boolean hasOpenReport(UUID reporterUuid, UUID targetUuid) throws SQLException {
        String sql = """
                SELECT 1 FROM moderation_reports
                WHERE reporter_uuid = ? AND target_uuid = ? AND status IN ('OPEN', 'IN_PROGRESS')
                LIMIT 1
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, reporterUuid.toString());
            ps.setString(2, targetUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public List<PlayerReport> findOpenReports(int limit) throws SQLException {
        String sql = """
                SELECT * FROM moderation_reports
                WHERE status IN ('OPEN', 'IN_PROGRESS')
                ORDER BY created_at DESC
                LIMIT ?
                """;
        List<PlayerReport> result = new ArrayList<>();
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(mapReportRow(rs));
                }
            }
        }
        return result;
    }

    public void updateReportDiscordInfo(long reportId, String threadId, String messageId) throws SQLException {
        String sql = "UPDATE moderation_reports SET discord_thread_id = ?, discord_message_id = ? WHERE id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, threadId);
            ps.setString(2, messageId);
            ps.setLong(3, reportId);
            ps.executeUpdate();
        }
    }

    public boolean updateReportStatusIngame(
            long reportId,
            String status,
            String staffName,
            String decisionType,
            String decisionNote,
            long now
    ) throws SQLException {
        String sql = """
                UPDATE moderation_reports
                SET status = ?, claimed_by_name = ?, decision_type = ?, decision_note = ?, updated_at = ?
                WHERE id = ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setString(2, staffName);
            ps.setString(3, decisionType);
            ps.setString(4, decisionNote);
            ps.setLong(5, now);
            ps.setLong(6, reportId);
            return ps.executeUpdate() > 0;
        }
    }

    private PlayerReport mapReportRow(ResultSet rs) throws SQLException {
        long claimedByIdVal = rs.getLong("claimed_by_id");
        Long claimedById = rs.wasNull() ? null : claimedByIdVal;
        return new PlayerReport(
                rs.getLong("id"),
                UUID.fromString(rs.getString("target_uuid")),
                rs.getString("target_name"),
                UUID.fromString(rs.getString("reporter_uuid")),
                rs.getString("reporter_name"),
                rs.getString("reason"),
                rs.getString("server_name"),
                rs.getString("status"),
                claimedById,
                rs.getString("claimed_by_name"),
                rs.getString("decision_type"),
                rs.getString("decision_note"),
                rs.getString("discord_thread_id"),
                rs.getString("discord_message_id"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"),
                rs.getString("evidence_name"),
                rs.getString("evidence_skin_url"),
                rs.getString("evidence_skin_model"),
                rs.getString("evidence_skin_png")
        );
    }

    // -------------------------------------------------------------------------
    // Row Mapper
    // -------------------------------------------------------------------------

    private Punishment mapRow(ResultSet rs) throws SQLException {
        String actorUuidStr = rs.getString("actor_uuid");
        int reasonIdVal = rs.getInt("reason_id");
        Integer reasonId = rs.wasNull() ? null : reasonIdVal;

        long expiresAtVal = rs.getLong("expires_at");
        Long expiresAt = rs.wasNull() ? null : expiresAtVal;

        long removedAtVal = rs.getLong("removed_at");
        Long removedAt = rs.wasNull() ? null : removedAtVal;

        long shortenedAtVal = rs.getLong("shortened_at");
        Long shortenedAt = rs.wasNull() ? null : shortenedAtVal;

        return new Punishment(
                rs.getLong("id"),
                PunishmentType.valueOf(rs.getString("type")),
                UUID.fromString(rs.getString("target_uuid")),
                rs.getString("target_name"),
                actorUuidStr != null ? UUID.fromString(actorUuidStr) : null,
                rs.getString("actor_name"),
                reasonId,
                rs.getString("reason"),
                rs.getLong("duration_millis"),
                rs.getLong("created_at"),
                expiresAt,
                rs.getInt("active") != 0,
                rs.getString("removed_by"),
                removedAt,
                rs.getString("removed_reason"),
                rs.getString("shortened_by"),
                shortenedAt,
                rs.getString("discord_thread_id")
        );
    }
}

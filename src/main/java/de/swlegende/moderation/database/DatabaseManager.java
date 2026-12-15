package de.swlegende.moderation.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import de.swlegende.moderation.config.ConfigManager;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Verwaltet die Datenbankverbindung via HikariCP für SQLite sowie MySQL / MariaDB.
 */
public class DatabaseManager {

    private final ConfigManager config;
    private final Logger logger;

    private HikariDataSource dataSource;
    private boolean sqlite;

    public DatabaseManager(ConfigManager config, Logger logger) {
        this.config = config;
        this.logger = logger;
    }

    public void initialize() throws SQLException {
        String type = config.getDatabaseType();
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("SWLegende-Moderation-Pool");

        if (type.equals("mysql") || type.equals("mariadb")) {
            this.sqlite = false;
            try {
                Class.forName("org.mariadb.jdbc.Driver");
            } catch (ClassNotFoundException ex) {
                throw new SQLException("MariaDB/MySQL JDBC-Treiber konnte nicht geladen werden.", ex);
            }
            String jdbcUrl = String.format(
                    "jdbc:mariadb://%s:%d/%s?useUnicode=true&characterEncoding=utf8&sslMode=%s",
                    config.getMysqlHost(),
                    config.getMysqlPort(),
                    config.getMysqlDatabase(),
                    config.isMysqlUseSsl() ? "trust" : "disable"
            );
            hikari.setJdbcUrl(jdbcUrl);
            hikari.setDriverClassName("org.mariadb.jdbc.Driver");
            hikari.setUsername(config.getMysqlUsername());
            hikari.setPassword(config.getMysqlPassword());
            hikari.setMaximumPoolSize(Math.max(2, config.getMysqlPoolSize()));
            hikari.setMinimumIdle(2);
            hikari.setConnectionTimeout(10_000L);
            hikari.setIdleTimeout(300_000L);
            hikari.setMaxLifetime(600_000L);
            logger.info("Verbinde mit MySQL/MariaDB Datenbank {}:{}/{} ...",
                    config.getMysqlHost(), config.getMysqlPort(), config.getMysqlDatabase());
        } else {
            this.sqlite = true;
            try {
                Class.forName("org.sqlite.JDBC");
            } catch (ClassNotFoundException ex) {
                throw new SQLException("SQLite JDBC-Treiber konnte nicht geladen werden.", ex);
            }
            Path dbPath = config.getDataDirectory().resolve(config.getSqliteFile());
            hikari.setJdbcUrl("jdbc:sqlite:" + dbPath.toAbsolutePath());
            hikari.setDriverClassName("org.sqlite.JDBC");
            hikari.setMaximumPoolSize(1);
            hikari.setConnectionTestQuery("SELECT 1");
            hikari.setConnectionInitSql("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=5000;");
            logger.info("Nutze lokale SQLite-Datenbank unter {}", dbPath.toAbsolutePath());
        }

        this.dataSource = new HikariDataSource(hikari);
        createSchema();
    }

    private void createSchema() throws SQLException {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS moderation_players (
                        uuid VARCHAR(36) PRIMARY KEY,
                        username VARCHAR(32) NOT NULL,
                        last_ip VARCHAR(45),
                        last_seen BIGINT NOT NULL
                    )
                    """);

            if (sqlite) {
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_punishments (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            type VARCHAR(16) NOT NULL,
                            target_uuid VARCHAR(36) NOT NULL,
                            target_name VARCHAR(32) NOT NULL,
                            actor_uuid VARCHAR(36),
                            actor_name VARCHAR(32) NOT NULL,
                            reason_id INTEGER,
                            reason VARCHAR(255) NOT NULL,
                            duration_millis BIGINT NOT NULL,
                            created_at BIGINT NOT NULL,
                            expires_at BIGINT,
                            active INTEGER NOT NULL DEFAULT 1,
                            removed_by VARCHAR(32),
                            removed_at BIGINT,
                            removed_reason VARCHAR(255),
                            shortened_by VARCHAR(32),
                            shortened_at BIGINT,
                            discord_thread_id VARCHAR(32)
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_notify_settings (
                            uuid VARCHAR(36) PRIMARY KEY,
                            notify_enabled INTEGER NOT NULL DEFAULT 1
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_verify_codes (
                            code VARCHAR(16) PRIMARY KEY,
                            uuid VARCHAR(36) NOT NULL,
                            username VARCHAR(32) NOT NULL,
                            expires_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_web_actions (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            action_type VARCHAR(24) NOT NULL,
                            punishment_id BIGINT NOT NULL,
                            actor_name VARCHAR(32) NOT NULL,
                            new_duration_millis BIGINT,
                            note VARCHAR(255),
                            processed INTEGER NOT NULL DEFAULT 0,
                            created_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_chat_messages (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            server_name VARCHAR(64) NOT NULL,
                            message TEXT NOT NULL,
                            created_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_chatlog_snapshots (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            punishment_id BIGINT,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            created_by VARCHAR(32) NOT NULL,
                            messages_json TEXT NOT NULL,
                            message_count INTEGER NOT NULL,
                            created_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_pack_tokens (
                            token VARCHAR(64) PRIMARY KEY,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            player_ip VARCHAR(64) NOT NULL,
                            expires_at BIGINT NOT NULL,
                            used INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS swlegende_player_stats (
                            uuid VARCHAR(36) PRIMARY KEY,
                            username VARCHAR(32) NOT NULL,
                            bananas BIGINT NOT NULL DEFAULT 0,
                            playtime_seconds BIGINT NOT NULL DEFAULT 0,
                            updated_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_reports (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            target_uuid VARCHAR(36) NOT NULL,
                            target_name VARCHAR(32) NOT NULL,
                            reporter_uuid VARCHAR(36) NOT NULL,
                            reporter_name VARCHAR(32) NOT NULL,
                            reason VARCHAR(128) NOT NULL,
                            server_name VARCHAR(64) NOT NULL,
                            status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
                            claimed_by_id BIGINT,
                            claimed_by_name VARCHAR(64),
                            decision_type VARCHAR(24),
                            decision_note VARCHAR(500),
                            discord_thread_id VARCHAR(32),
                            discord_message_id VARCHAR(32),
                            created_at BIGINT NOT NULL,
                            updated_at BIGINT NOT NULL
                        )
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_report_notes (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            report_id BIGINT NOT NULL,
                            sender_type VARCHAR(16) NOT NULL,
                            sender_name VARCHAR(64) NOT NULL,
                            content TEXT NOT NULL,
                            decision_type VARCHAR(24),
                            created_at BIGINT NOT NULL
                        )
                        """);
            } else {
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_punishments (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            type VARCHAR(16) NOT NULL,
                            target_uuid VARCHAR(36) NOT NULL,
                            target_name VARCHAR(32) NOT NULL,
                            actor_uuid VARCHAR(36),
                            actor_name VARCHAR(32) NOT NULL,
                            reason_id INT,
                            reason VARCHAR(255) NOT NULL,
                            duration_millis BIGINT NOT NULL,
                            created_at BIGINT NOT NULL,
                            expires_at BIGINT,
                            active TINYINT(1) NOT NULL DEFAULT 1,
                            removed_by VARCHAR(32),
                            removed_at BIGINT,
                            removed_reason VARCHAR(255),
                            shortened_by VARCHAR(32),
                            shortened_at BIGINT,
                            discord_thread_id VARCHAR(32)
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_notify_settings (
                            uuid VARCHAR(36) PRIMARY KEY,
                            notify_enabled TINYINT(1) NOT NULL DEFAULT 1
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_verify_codes (
                            code VARCHAR(16) PRIMARY KEY,
                            uuid VARCHAR(36) NOT NULL,
                            username VARCHAR(32) NOT NULL,
                            expires_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_web_actions (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            action_type VARCHAR(24) NOT NULL,
                            punishment_id BIGINT NOT NULL,
                            actor_name VARCHAR(32) NOT NULL,
                            new_duration_millis BIGINT,
                            note VARCHAR(255),
                            processed TINYINT(1) NOT NULL DEFAULT 0,
                            created_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_chat_messages (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            server_name VARCHAR(64) NOT NULL,
                            message TEXT NOT NULL,
                            created_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_chatlog_snapshots (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            punishment_id BIGINT,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            created_by VARCHAR(32) NOT NULL,
                            messages_json LONGTEXT NOT NULL,
                            message_count INT NOT NULL,
                            created_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_pack_tokens (
                            token VARCHAR(64) PRIMARY KEY,
                            player_uuid VARCHAR(36) NOT NULL,
                            player_name VARCHAR(32) NOT NULL,
                            player_ip VARCHAR(64) NOT NULL,
                            expires_at BIGINT NOT NULL,
                            used TINYINT(1) NOT NULL DEFAULT 0
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS swlegende_player_stats (
                            uuid VARCHAR(36) PRIMARY KEY,
                            username VARCHAR(32) NOT NULL,
                            bananas BIGINT NOT NULL DEFAULT 0,
                            playtime_seconds BIGINT NOT NULL DEFAULT 0,
                            updated_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_reports (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            target_uuid VARCHAR(36) NOT NULL,
                            target_name VARCHAR(32) NOT NULL,
                            reporter_uuid VARCHAR(36) NOT NULL,
                            reporter_name VARCHAR(32) NOT NULL,
                            reason VARCHAR(128) NOT NULL,
                            server_name VARCHAR(64) NOT NULL,
                            status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
                            claimed_by_id BIGINT NULL,
                            claimed_by_name VARCHAR(64) NULL,
                            decision_type VARCHAR(24) NULL,
                            decision_note VARCHAR(500) NULL,
                            discord_thread_id VARCHAR(32) NULL,
                            discord_message_id VARCHAR(32) NULL,
                            created_at BIGINT NOT NULL,
                            updated_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
                stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS moderation_report_notes (
                            id BIGINT AUTO_INCREMENT PRIMARY KEY,
                            report_id BIGINT NOT NULL,
                            sender_type VARCHAR(16) NOT NULL,
                            sender_name VARCHAR(64) NOT NULL,
                            content TEXT NOT NULL,
                            decision_type VARCHAR(24) NULL,
                            created_at BIGINT NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
            }

            addColumnSafely(stmt, "moderation_reports", "evidence_name", "VARCHAR(32)");
            addColumnSafely(stmt, "moderation_reports", "evidence_skin_url", "VARCHAR(512)");
            addColumnSafely(stmt, "moderation_reports", "evidence_skin_model", "VARCHAR(16)");
            addColumnSafely(stmt, "moderation_reports", "evidence_skin_png", sqlite ? "TEXT" : "LONGTEXT");

            createIndexSafely(stmt, "idx_players_username", "moderation_players (username)");
            createIndexSafely(stmt, "idx_punishments_lookup", "moderation_punishments (target_uuid, type, active)");
            createIndexSafely(stmt, "idx_punishments_active_type", "moderation_punishments (type, active)");
            createIndexSafely(stmt, "idx_chat_player_time", "moderation_chat_messages (player_uuid, created_at)");
            createIndexSafely(stmt, "idx_chatlog_punishment", "moderation_chatlog_snapshots (punishment_id)");
            createIndexSafely(stmt, "idx_reports_status", "moderation_reports (status)");
            createIndexSafely(stmt, "idx_reports_target", "moderation_reports (target_uuid, created_at)");
            createIndexSafely(stmt, "idx_report_notes_report", "moderation_report_notes (report_id)");
        }
    }

    private void addColumnSafely(Statement stmt, String table, String column, String definition) {
        try {
            stmt.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        } catch (SQLException ignored) {
            // Spalte existiert bereits
        }
    }

    private void createIndexSafely(Statement stmt, String indexName, String target) {
        try {
            if (sqlite) {
                stmt.executeUpdate("CREATE INDEX IF NOT EXISTS " + indexName + " ON " + target);
            } else {
                stmt.executeUpdate("CREATE INDEX " + indexName + " ON " + target);
            }
        } catch (SQLException ignored) {
            // Index existiert bereits auf MySQL/MariaDB
        }
    }

    public Connection getConnection() throws SQLException {
        if (dataSource == null || dataSource.isClosed()) {
            throw new SQLException("Datenbankverbindung ist nicht initialisiert.");
        }
        return dataSource.getConnection();
    }

    public boolean isSqlite() {
        return sqlite;
    }

    public boolean isHealthy() {
        if (dataSource == null || dataSource.isClosed()) {
            return false;
        }
        try (Connection conn = dataSource.getConnection()) {
            return conn.isValid(3);
        } catch (SQLException ex) {
            return false;
        }
    }

    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}

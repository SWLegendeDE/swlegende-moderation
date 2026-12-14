package de.swlegende.moderation.config;

import de.swlegende.moderation.util.DurationUtil;
import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.*;

/**
 * Lädt und verwaltet die {@code config.yml} inklusive Hot-Reload.
 */
public class ConfigManager {

    private final Path dataDirectory;
    private final Path configPath;
    private final Logger logger;

    private volatile Map<String, Object> root = Collections.emptyMap();
    private volatile Map<Integer, ReasonTemplate> banReasons = Collections.emptyMap();
    private volatile Map<Integer, ReasonTemplate> muteReasons = Collections.emptyMap();
    private volatile Map<Integer, ReportReasonTemplate> reportReasons = Collections.emptyMap();
    private volatile Set<String> blockedMuteCommands = Collections.emptySet();
    private volatile ZoneId zoneId = ZoneId.of("Europe/Berlin");

    public ConfigManager(Path dataDirectory, Logger logger) {
        this.dataDirectory = dataDirectory;
        this.configPath = dataDirectory.resolve("config.yml");
        this.logger = logger;
    }

    public void load() throws IOException {
        Files.createDirectories(dataDirectory);
        if (!Files.exists(configPath)) {
            try (InputStream in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
                if (in == null) {
                    throw new IOException("Standard config.yml wurde im Plugin-Archiv nicht gefunden!");
                }
                Files.copy(in, configPath);
                logger.info("Standard config.yml wurde erstellt unter {}", configPath);
            }
        }

        Yaml yaml = new Yaml();
        String content = Files.readString(configPath, StandardCharsets.UTF_8);
        Object loaded = yaml.load(content);
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new IOException("Ungültige config.yml: Root muss ein YAML-Objekt sein.");
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = (Map<String, Object>) map;
        this.root = parsed;

        String tz = getString("general.timezone", "Europe/Berlin");
        try {
            this.zoneId = ZoneId.of(tz);
        } catch (Exception ex) {
            logger.warn("Ungültige Zeitzone '{}' in config.yml, nutze Europe/Berlin.", tz);
            this.zoneId = ZoneId.of("Europe/Berlin");
        }

        Set<String> blocked = new HashSet<>();
        for (String cmd : getStringList("general.blocked-mute-commands", List.of("msg", "tell", "w", "r", "reply", "me"))) {
            String normalized = cmd.trim().toLowerCase(Locale.ROOT);
            if (normalized.startsWith("/")) {
                normalized = normalized.substring(1);
            }
            if (!normalized.isEmpty()) {
                blocked.add(normalized);
            }
        }
        this.blockedMuteCommands = Collections.unmodifiableSet(blocked);

        this.banReasons = Collections.unmodifiableMap(parseReasons("ban-reasons"));
        this.muteReasons = Collections.unmodifiableMap(parseReasons("mute-reasons"));
        this.reportReasons = Collections.unmodifiableMap(parseReportReasons("report.reasons"));

        logger.info("Konfiguration geladen: {} Ban-Gründe, {} Mute-Gründe, {} Report-Gründe, DB-Typ: {}",
                banReasons.size(), muteReasons.size(), reportReasons.size(), getDatabaseType());
    }

    private Map<Integer, ReasonTemplate> parseReasons(String sectionKey) {
        Map<Integer, ReasonTemplate> result = new TreeMap<>();
        Object sectionObj = getPath(sectionKey);
        if (!(sectionObj instanceof Map<?, ?> section)) {
            return result;
        }
        for (Map.Entry<?, ?> entry : section.entrySet()) {
            try {
                int id = Integer.parseInt(String.valueOf(entry.getKey()).trim());
                if (!(entry.getValue() instanceof Map<?, ?> item)) {
                    continue;
                }
                String name = String.valueOf(item.get("name")).trim();
                String durationStr = String.valueOf(item.get("duration")).trim();
                long durationMs = DurationUtil.parseDuration(durationStr);
                result.put(id, new ReasonTemplate(id, name, durationMs));
            } catch (Exception ex) {
                logger.warn("Ungültiger Eintrag in '{}' mit Key '{}': {}", sectionKey, entry.getKey(), ex.getMessage());
            }
        }
        return result;
    }

    private Map<Integer, ReportReasonTemplate> parseReportReasons(String sectionKey) {
        Map<Integer, ReportReasonTemplate> result = new TreeMap<>();
        Object sectionObj = getPath(sectionKey);
        if (sectionObj instanceof Map<?, ?> section) {
            for (Map.Entry<?, ?> entry : section.entrySet()) {
                try {
                    int id = Integer.parseInt(String.valueOf(entry.getKey()).trim());
                    if (!(entry.getValue() instanceof Map<?, ?> item)) {
                        continue;
                    }
                    String key = item.get("key") != null ? String.valueOf(item.get("key")).trim().toUpperCase(Locale.ROOT) : "SONSTIGES";
                    String name = item.get("name") != null ? String.valueOf(item.get("name")).trim() : key;
                    String material = item.get("material") != null ? String.valueOf(item.get("material")).trim().toUpperCase(Locale.ROOT) : "PAPER";
                    int slot = item.get("slot") instanceof Number n ? n.intValue() : (9 + Math.min(id, 7));
                    String color = item.get("color") != null ? String.valueOf(item.get("color")).trim() : "#FF5555";
                    String description = item.get("description") != null ? String.valueOf(item.get("description")).trim() : "";
                    result.put(id, new ReportReasonTemplate(id, key, name, material, slot, color, description));
                } catch (Exception ex) {
                    logger.warn("Ungültiger Eintrag in '{}' mit Key '{}': {}", sectionKey, entry.getKey(), ex.getMessage());
                }
            }
        }
        if (result.isEmpty()) {
            result.put(1, new ReportReasonTemplate(1, "CLIENT-MODS", "Hacking / Client-Mods", "IRON_SWORD", 10, "#FF5555", "Unerlaubte Modifikationen, KillAura, Fly, Reach"));
            result.put(2, new ReportReasonTemplate(2, "CHAT", "Chatverhalten", "PAPER", 11, "#FFAA00", "Beleidigungen, Spam, Werbung oder Provokation"));
            result.put(3, new ReportReasonTemplate(3, "BUG-USING", "Bugusing", "PISTON", 12, "#F59E0B", "Ausnutzen von Spielfehlern oder Glitches"));
            result.put(4, new ReportReasonTemplate(4, "TEAMING", "Teaming", "GOLDEN_APPLE", 13, "#FACC15", "Unerlaubtes Teaming mit gegnerischen Spielern"));
            result.put(5, new ReportReasonTemplate(5, "SKIN", "Unangemessener Skin", "LEATHER_CHESTPLATE", 14, "#EC4899", "Anstößiger oder verbotener Skin"));
            result.put(6, new ReportReasonTemplate(6, "USERNAME", "Unangemessener Name", "NAME_TAG", 15, "#A855F7", "Beleidigender oder unzulässiger Spielername"));
            result.put(7, new ReportReasonTemplate(7, "BEHAVIOUR", "Fehlverhalten", "BARRIER", 16, "#EF4444", "Trolling, Griefing oder sonstiges Fehlverhalten"));
        }
        return result;
    }

    public Path getDataDirectory() {
        return dataDirectory;
    }

    public ZoneId getZoneId() {
        return zoneId;
    }

    public String getAppealUrl() {
        return getString("general.appeal-url", "www.swlegende.de/go/ea");
    }

    public boolean isDefaultNotifyEnabled() {
        return getBoolean("general.default-notify-enabled", true);
    }

    public Set<String> getBlockedMuteCommands() {
        return blockedMuteCommands;
    }

    // Database settings
    public String getDatabaseType() {
        return getString("database.type", "sqlite").trim().toLowerCase(Locale.ROOT);
    }

    public String getSqliteFile() {
        return getString("database.sqlite.file", "moderation.db");
    }

    public String getMysqlHost() {
        return getString("database.mysql.host", "127.0.0.1");
    }

    public int getMysqlPort() {
        return getInt("database.mysql.port", 3306);
    }

    public String getMysqlDatabase() {
        return getString("database.mysql.database", "swlegende_moderation");
    }

    public String getMysqlUsername() {
        return getString("database.mysql.username", "root");
    }

    public String getMysqlPassword() {
        return getString("database.mysql.password", "");
    }

    public int getMysqlPoolSize() {
        return getInt("database.mysql.pool-size", 10);
    }

    public boolean isMysqlUseSsl() {
        return getBoolean("database.mysql.use-ssl", false);
    }

    // Discord settings
    public boolean isDiscordEnabled() {
        return getBoolean("discord.enabled", true);
    }

    public String getDiscordBotToken() {
        String configured = getString("discord.bot-token", "").trim();
        if (!configured.isEmpty() && !configured.equalsIgnoreCase("DEIN_DISCORD_BOT_TOKEN_HIER")) {
            return configured;
        }
        String envToken = System.getenv("DISCORD_BOT_TOKEN");
        return envToken != null ? envToken.trim() : configured;
    }

    public String getDiscordActivityType() {
        return getString("discord.activity-type", "WATCHING").trim().toUpperCase(Locale.ROOT);
    }

    public String getDiscordActivityText() {
        return getString("discord.activity-text", "swlegende.de");
    }

    public String getDiscordBrandName() {
        return getString("discord.brand-name", "SWLegende");
    }

    public String getDiscordFooterText() {
        return getString("discord.footer-text", "SWLegende");
    }

    public String getDiscordBrandIconUrl() {
        return getString("discord.brand-icon-url", "").trim();
    }

    public String getDiscordAvatarUrlTemplate() {
        return getString("discord.avatar-url-template", "https://mc-heads.net/avatar/{uuid}/128").trim();
    }

    public String getDiscordBanThreadsChannelId() {
        return getString("discord.channels.ban-threads-channel-id", "").trim();
    }

    public String getDiscordMuteThreadsChannelId() {
        return getString("discord.channels.mute-threads-channel-id", "").trim();
    }

    public String getDiscordBanLogChannelId() {
        return getString("discord.channels.ban-log-channel-id", "").trim();
    }

    public String getDiscordMuteLogChannelId() {
        return getString("discord.channels.mute-log-channel-id", "").trim();
    }

    public String getDiscordKickLogChannelId() {
        return getString("discord.channels.kick-log-channel-id", "").trim();
    }

    public String getDiscordRankLogChannelId() {
        return getString("discord.channels.rank-log-channel-id", "").trim();
    }

    public String getDiscordBuildLogChannelId() {
        return getString("discord.channels.build-log-channel-id", "").trim();
    }

    public String getDiscordAppealNotifyChannelId() {
        return getString("discord.channels.appeal-notify-channel-id", "").trim();
    }

    public String getDiscordChatlogChannelId() {
        return getString("discord.channels.chatlog-channel-id", "").trim();
    }

    public String getDiscordReportThreadsChannelId() {
        return getString("discord.channels.report-threads-channel-id", "").trim();
    }

    public List<String> getDiscordAppealPingRoleIds() {
        return getStringList("discord.appeal-ping-role-ids", List.of());
    }

    public List<String> getDiscordReportPingRoleIds() {
        return getStringList("discord.report-ping-role-ids", List.of("1579441004187090954", "1579441007177502800"));
    }

    // -------------------------------------------------------------------------
    // Report-System
    // -------------------------------------------------------------------------

    public boolean isReportEnabled() {
        return getBoolean("report.enabled", true);
    }

    public int getReportCooldownSeconds() {
        return Math.max(0, getInt("report.cooldown-seconds", 60));
    }

    public String getReportGuiTitle() {
        return getString("report.gui-title", "<gradient:#FF2020:#2B0505><bold>Report</bold></gradient> <dark_gray>» <red>{target}");
    }

    public Map<Integer, ReportReasonTemplate> getReportReasons() {
        return reportReasons;
    }

    public Optional<ReportReasonTemplate> findReportReason(String input) {
        if (input == null || input.isBlank()) {
            return Optional.empty();
        }
        String trimmed = input.trim();
        try {
            int id = Integer.parseInt(trimmed);
            ReportReasonTemplate byId = reportReasons.get(id);
            if (byId != null) {
                return Optional.of(byId);
            }
        } catch (NumberFormatException ignored) {
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (ReportReasonTemplate reason : reportReasons.values()) {
            if (reason.key().equalsIgnoreCase(trimmed)
                    || reason.displayName().equalsIgnoreCase(trimmed)
                    || reason.key().replace("-", "").equalsIgnoreCase(lower.replace("-", ""))) {
                return Optional.of(reason);
            }
        }
        return Optional.empty();
    }

    public String getReportPrefix() {
        return getString("messages.report-prefix", "<gradient:#FF2020:#2B0505><bold>Report</bold></gradient> <dark_gray>»</dark_gray> ");
    }

    // -------------------------------------------------------------------------
    // Server Resource Pack
    // -------------------------------------------------------------------------

    public boolean isResourcePackEnabled() {
        return getBoolean("resource-pack.enabled", false);
    }

    public boolean isResourcePackRequired() {
        return getBoolean("resource-pack.required", true);
    }

    public String getResourcePackUrlTemplate() {
        return getString("resource-pack.url-template", "").trim();
    }

    public String getResourcePackSha1() {
        return getString("resource-pack.sha1", "").trim();
    }

    public String getResourcePackUuid() {
        return getString("resource-pack.pack-uuid", "574c6567-656e-4465-8001-000000000001").trim();
    }

    public String getResourcePackPrompt() {
        return getString(
                "resource-pack.prompt",
                "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>\n<gray>Bitte akzeptiere das offizielle <yellow>Server-Texturepack<gray> (<#FF6B6B>Pflicht<gray>)."
        );
    }

    // -------------------------------------------------------------------------
    // Nick-System
    // -------------------------------------------------------------------------

    public boolean isNickEnabled() {
        return getBoolean("nick.enabled", true);
    }

    public int getNickMonsterRankChance() {
        return Math.max(0, Math.min(100, getInt("nick.monster-rank-chance", 12)));
    }

    public int getNickMonsterPlusRankChance() {
        return Math.max(0, Math.min(100, getInt("nick.monster-plus-rank-chance", 6)));
    }

    public int getNickRareCapeChance() {
        return Math.max(0, Math.min(100, getInt("nick.rare-cape-chance", 20)));
    }

    public Set<String> getNickTeamBlacklist() {
        Set<String> out = new HashSet<>();
        for (String name : getStringList("nick.team-blacklist", List.of("SWLegende", "SWLegendeLIVE", "cheatwrld", "peroonic"))) {
            String trimmed = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    public List<String> getNicknames() {
        return getStringList("nick.nicknames", List.of(
                "LukasPlaysMC", "JonasPvP", "FinnCraftHD", "MikaGaming", "LeonPlays",
                "NoahBuildz", "EliasMC", "BenjiPvP", "TimonCraft", "JanikLP",
                "MoritzMC", "FabianPlays", "NiklasHD", "TobiasCraft", "PascalMC",
                "KilianPvP", "MarlonPlays", "JannisMC", "RobinCraft", "SvenPlays"
        ));
    }

    public List<String> getRareCapeNicknames() {
        return getStringList("nick.rare-cape-nicknames", List.of(
                "slicedlime", "Xisuma", "Grian", "MumboJumbo", "CaptainSparklez",
                "DanTDM", "Ph1LzA", "fruitberries", "Illumina", "Couriway",
                "Feinberg", "Purpled", "Wallibear", "TapL", "Wisp",
                "TimeDeo", "BastiGHG", "Paluten", "SparkofPhoenix", "CastCrafter"
        ));
    }

    public Map<String, String> getDiscordRankColors() {
        Object sectionObj = getPath("discord.rank-colors");
        Map<String, String> result = new HashMap<>();
        if (sectionObj instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    result.put(
                            String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT),
                            String.valueOf(entry.getValue()).trim()
                    );
                }
            }
        }
        return result;
    }

    public String getDiscordThreadNameFormat() {
        return getString("discord.threads.name-format", "{player}-{timestamp}");
    }

    public boolean isDiscordArchiveOnRemove() {
        return getBoolean("discord.threads.archive-on-remove", false);
    }

    // Reasons
    public Map<Integer, ReasonTemplate> getBanReasons() {
        return banReasons;
    }

    public Map<Integer, ReasonTemplate> getMuteReasons() {
        return muteReasons;
    }

    public Optional<ReasonTemplate> getBanReason(int id) {
        return Optional.ofNullable(banReasons.get(id));
    }

    public Optional<ReasonTemplate> getMuteReason(int id) {
        return Optional.ofNullable(muteReasons.get(id));
    }

    // Messages
    public String getPrefix() {
        return getString("messages.prefix", "<gradient:#FF2020:#2B0505><bold>Moderation</bold></gradient> <dark_gray>»</dark_gray> ");
    }

    public String getReasonEntryFormat() {
        return getString("messages.reason-entry", "<gray>↳ <dark_aqua>{id} <gray>» <aqua>{reason} <dark_gray>[{duration}]");
    }

    public String getBanUsage() {
        return getString("messages.ban-usage", "<gray>Nutze: <aqua>/ban <Spieler> <Grund-ID>");
    }

    public String getMuteUsage() {
        return getString("messages.mute-usage", "<gray>Nutze: <aqua>/mute <Spieler> <Grund-ID>");
    }

    public List<String> getBanScreenTemporary() {
        return getStringList("messages.ban-screen-temporary", List.of(
                "<dark_gray><strikethrough>                                        </strikethrough>",
                "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>",
                "",
                "<red>Du wurdest für <yellow>{duration}</yellow> gebannt.",
                "<gray>Verbleibende Zeit: <yellow>{remaining}",
                "<gray>Grund: <#FF5555>{reason}",
                "<gray>Ban-ID: <dark_gray>#{id}",
                "",
                "<gray>Entbannungsantrag: <aqua>{appeal_url}",
                "<dark_gray><strikethrough>                                        </strikethrough>"
        ));
    }

    public List<String> getBanScreenPermanent() {
        return getStringList("messages.ban-screen-permanent", List.of(
                "<dark_gray><strikethrough>                                        </strikethrough>",
                "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>",
                "",
                "<red>Du wurdest <dark_red>Permanent</dark_red> gebannt.",
                "<gray>Verbleibende Zeit: <dark_red>Permanent",
                "<gray>Grund: <#FF5555>{reason}",
                "<gray>Ban-ID: <dark_gray>#{id}",
                "",
                "<gray>Entbannungsantrag: <aqua>{appeal_url}",
                "<dark_gray><strikethrough>                                        </strikethrough>"
        ));
    }

    public List<String> getMuteMessage() {
        return getStringList("messages.mute-message", List.of(
                "<dark_gray><strikethrough>                                        </strikethrough>",
                "{prefix}<red>Du wurdest aus dem Chat ausgeschlossen.",
                "<gray>Verbleibende Zeit: <yellow>{remaining}",
                "<gray>Grund: <#FF5555>{reason}",
                "<gray>Entbannungsantrag: <aqua><click:open_url:'https://{appeal_url}'>{appeal_url}</click>",
                "<dark_gray><strikethrough>                                        </strikethrough>"
        ));
    }

    public List<String> getKickScreen() {
        return getStringList("messages.kick-screen", List.of(
                "<dark_gray><strikethrough>                                        </strikethrough>",
                "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>",
                "",
                "<red>Du wurdest vom Netzwerk gekickt.",
                "<gray>Grund: <#FF5555>{reason}",
                "<dark_gray><strikethrough>                                        </strikethrough>"
        ));
    }

    public String getNotifyMessage(String key, String fallback) {
        return getString("messages.notify." + key, fallback);
    }

    // Generic path helpers
    private Object getPath(String dottedPath) {
        String[] parts = dottedPath.split("\\.");
        Object current = root;
        for (String part : parts) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    public String getString(String path, String defaultValue) {
        Object val = getPath(path);
        return val != null ? String.valueOf(val) : defaultValue;
    }

    public boolean getBoolean(String path, boolean defaultValue) {
        Object val = getPath(path);
        if (val instanceof Boolean b) {
            return b;
        }
        if (val != null) {
            return Boolean.parseBoolean(String.valueOf(val));
        }
        return defaultValue;
    }

    public int getInt(String path, int defaultValue) {
        Object val = getPath(path);
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val != null) {
            try {
                return Integer.parseInt(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return defaultValue;
    }

    public List<String> getStringList(String path, List<String> defaultValue) {
        Object val = getPath(path);
        if (val instanceof List<?> list) {
            List<String> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(item == null ? "" : String.valueOf(item));
            }
            return out;
        }
        return defaultValue;
    }
}

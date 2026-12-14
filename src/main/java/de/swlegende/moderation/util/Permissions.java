package de.swlegende.moderation.util;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;

import java.util.List;

/**
 * Zentrale Sammlung aller LuckPerms-Permissions für das SWLegende Moderation-System.
 */
public final class Permissions {

    public static final String ALL = "moderation.*";

    // Ban Permissions
    public static final String BAN = "moderation.ban";
    public static final String BAN_REASON_PREFIX = "moderation.ban.reason.";
    public static final String BAN_REASON_ALL = "moderation.ban.reason.*";
    public static final String BAN_CUSTOM = "moderation.ban.custom";
    public static final String BAN_BYPASS = "moderation.ban.bypass";
    public static final String BAN_BYPASS_OVERRIDE = "moderation.ban.bypass.override";

    // Mute Permissions
    public static final String MUTE = "moderation.mute";
    public static final String MUTE_REASON_PREFIX = "moderation.mute.reason.";
    public static final String MUTE_REASON_ALL = "moderation.mute.reason.*";
    public static final String MUTE_CUSTOM = "moderation.mute.custom";
    public static final String MUTE_BYPASS = "moderation.mute.bypass";
    public static final String MUTE_BYPASS_OVERRIDE = "moderation.mute.bypass.override";

    // Unban / Unmute / Kick / Build Permissions
    public static final String UNBAN = "moderation.unban";
    public static final String UNMUTE = "moderation.unmute";
    public static final String KICK = "moderation.kick";
    public static final String KICK_BYPASS = "moderation.kick.bypass";
    public static final String KICK_BYPASS_OVERRIDE = "moderation.kick.bypass.override";
    public static final String BUILD = "build.use";
    public static final String BUILD_OTHERS = "build.others";
    public static final String MOD_BUILD = "moderation.build";
    public static final String MOD_BUILD_OTHERS = "moderation.build.others";

    // Shorten Permissions
    public static final String SHORTEN_BAN = "moderation.shorten.ban";
    public static final String SHORTEN_MUTE = "moderation.shorten.mute";
    public static final String SHORTEN_ALL = "moderation.shorten.*";

    // Info / History / Notify / Chatlog / Report / Admin
    public static final String CHECK = "moderation.check";
    public static final String HISTORY = "moderation.history";
    public static final String NOTIFY = "moderation.notify";
    public static final String CHATLOG = "moderation.chatlog";
    public static final String REPORT_SEE = "moderation.report.see";
    public static final String REPORT_MANAGE = "moderation.report.manage";
    public static final String REPORT_BYPASS = "moderation.report.bypass";
    public static final String REPORT_COOLDOWN_BYPASS = "moderation.report.cooldown.bypass";
    public static final String REPORT_ALL = "moderation.report.*";
    public static final String BANANEN_SET = "swlegende.bananen.set";
    public static final String BANANEN_ADD = "swlegende.bananen.add";
    public static final String BANANEN_REMOVE = "swlegende.bananen.remove";
    public static final String BANANEN_ALL = "swlegende.bananen.*";
    public static final String SCOREBOARD_RELOAD = "swlegende.scoreboard.reload";
    public static final String SCOREBOARD_ALL = "swlegende.scoreboard.*";
    public static final String NICK_USE = "swlegende.nick.use";
    public static final String NICK_CUSTOM = "swlegende.nick.custom";
    public static final String NICK_REALNAME = "swlegende.nick.realname";
    public static final String NICK_ALL = "swlegende.nick.*";
    public static final String ADMIN = "moderation.admin";
    public static final String RELOAD = "moderation.reload";

    private Permissions() {
    }

    public static String banReason(int id) {
        return BAN_REASON_PREFIX + id;
    }

    public static String muteReason(int id) {
        return MUTE_REASON_PREFIX + id;
    }

    /**
     * Prüft eine Permission unter voller Berücksichtigung von LuckPerms-Negationen (-permission)
     * und Wildcards (moderation.*, swlegende.bananen.*, moderation.ban.reason.* usw.).
     */
    public static boolean has(CommandSource source, String permission) {
        Tristate value = source.getPermissionValue(permission);
        if (value == Tristate.TRUE) {
            return true;
        }
        if (value == Tristate.FALSE) {
            return false;
        }
        if (source.hasPermission(permission)) {
            return true;
        }
        if (permission.startsWith("swlegende.bananen.")) {
            return source.hasPermission(BANANEN_ALL) || source.hasPermission(ALL);
        }
        return false;
    }

    public static boolean canUseBanReason(CommandSource source, int reasonId) {
        String specific = banReason(reasonId);
        Tristate specificState = source.getPermissionValue(specific);
        if (specificState == Tristate.FALSE) {
            return false;
        }
        if (specificState == Tristate.TRUE) {
            return true;
        }
        return source.hasPermission(specific)
                || source.hasPermission(BAN_REASON_ALL)
                || source.hasPermission("moderation.ban.*")
                || source.hasPermission(ALL);
    }

    public static boolean canUseMuteReason(CommandSource source, int reasonId) {
        String specific = muteReason(reasonId);
        Tristate specificState = source.getPermissionValue(specific);
        if (specificState == Tristate.FALSE) {
            return false;
        }
        if (specificState == Tristate.TRUE) {
            return true;
        }
        return source.hasPermission(specific)
                || source.hasPermission(MUTE_REASON_ALL)
                || source.hasPermission("moderation.mute.*")
                || source.hasPermission(ALL);
    }

    public static boolean canShortenBan(CommandSource source) {
        return checkWithParents(source, SHORTEN_BAN, SHORTEN_ALL, ALL);
    }

    public static boolean canShortenMute(CommandSource source) {
        return checkWithParents(source, SHORTEN_MUTE, SHORTEN_ALL, ALL);
    }

    public static boolean canReload(CommandSource source) {
        return checkWithParents(source, RELOAD, ADMIN, ALL);
    }

    public static boolean canUseBuild(CommandSource source) {
        return checkWithParents(source, BUILD, MOD_BUILD, ALL);
    }

    public static boolean canUseBuildOthers(CommandSource source) {
        return checkWithParents(source, BUILD_OTHERS, MOD_BUILD_OTHERS, ALL);
    }

    public static boolean canReloadScoreboard(CommandSource source) {
        return checkWithParents(source, SCOREBOARD_RELOAD, SCOREBOARD_ALL, ADMIN, ALL);
    }

    public static boolean canUseNick(CommandSource source) {
        return checkWithParents(source, NICK_USE, NICK_ALL, ALL);
    }

    public static boolean canUseCustomNick(CommandSource source) {
        return checkWithParents(source, NICK_CUSTOM, NICK_ALL, ALL);
    }

    public static boolean canUseRealname(CommandSource source) {
        return checkWithParents(source, NICK_REALNAME, NICK_ALL, ADMIN, ALL);
    }

    public static boolean canSeeReports(CommandSource source) {
        return checkWithParents(source, REPORT_SEE, REPORT_MANAGE, REPORT_ALL, ADMIN, ALL);
    }

    public static boolean canManageReports(CommandSource source) {
        return checkWithParents(source, REPORT_MANAGE, REPORT_ALL, ADMIN, ALL);
    }

    public static boolean hasReportBypass(CommandSource source) {
        return checkWithParents(source, REPORT_BYPASS, REPORT_ALL, ALL);
    }

    public static boolean hasReportCooldownBypass(CommandSource source) {
        return checkWithParents(source, REPORT_COOLDOWN_BYPASS, REPORT_ALL, ADMIN, ALL);
    }

    private static boolean checkWithParents(CommandSource source, String specific, String... parents) {
        Tristate specificState = source.getPermissionValue(specific);
        if (specificState == Tristate.FALSE) {
            return false;
        }
        if (specificState == Tristate.TRUE || source.hasPermission(specific)) {
            return true;
        }
        for (String parent : parents) {
            if (source.hasPermission(parent)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> allDocumentedPermissions() {
        return List.of(
                "moderation.* - Vollzugriff auf alle Moderation-Befehle",
                "moderation.ban - Zugriff auf /ban",
                "moderation.ban.reason.<id> - Erlaubt bestimmten Ban-Grund (z.B. .1 bis .11)",
                "moderation.ban.reason.* - Erlaubt alle vordefinierten Ban-Gründe",
                "moderation.ban.custom - Erlaubt /ban <Spieler> custom <Dauer> <Grund>",
                "moderation.ban.bypass - Schutz vor Bans",
                "moderation.ban.bypass.override - Darf Spieler mit ban.bypass bannen",
                "moderation.mute - Zugriff auf /mute",
                "moderation.mute.reason.<id> - Erlaubt bestimmten Mute-Grund (z.B. .1 bis .8)",
                "moderation.mute.reason.* - Erlaubt alle vordefinierten Mute-Gründe",
                "moderation.mute.custom - Erlaubt /mute <Spieler> custom <Dauer> <Grund>",
                "moderation.mute.bypass - Schutz vor Mutes",
                "moderation.mute.bypass.override - Darf Spieler mit mute.bypass muten",
                "moderation.unban - Zugriff auf /unban",
                "moderation.unmute - Zugriff auf /unmute",
                "moderation.kick - Zugriff auf /kick <Spieler> [Grund]",
                "moderation.kick.bypass - Schutz vor Kicks",
                "moderation.kick.bypass.override - Darf Spieler mit kick.bypass kicken",
                "build.use (oder moderation.build) - Eigener Build-Modus (/build)",
                "build.others (oder moderation.build.others) - Build-Modus für andere (/build <Spieler>)",
                "moderation.shorten.ban - Bans verkürzen (/shorten ban, /shortenban)",
                "moderation.shorten.mute - Mutes verkürzen (/shorten mute, /shortenmute)",
                "moderation.shorten.* - Bans & Mutes verkürzen",
                "moderation.check - Aktive Strafen prüfen (/check <Spieler|#ID>)",
                "moderation.history - Strafverlauf in /check einsehen",
                "moderation.notify - Team-Benachrichtigungen (/notify on|off)",
                "moderation.chatlog - 24h-Chatlog erstellen & an Discord senden (/chatlog <Spieler>)",
                "moderation.report.see - Live-Report-Benachrichtigungen sehen & /reports einsehen",
                "moderation.report.manage - Reports ingame bearbeiten/schließen (/reports)",
                "moderation.report.bypass - Schutz davor, per /report gemeldet zu werden",
                "moderation.report.cooldown.bypass - Kein Cooldown beim Melden per /report",
                "moderation.report.* - Vollzugriff auf das Report-System",
                "swlegende.bananen.set - Bananen setzen (/bananen set <Spieler> <Anzahl>)",
                "swlegende.bananen.add - Bananen geben (/bananen add <Spieler> <Anzahl>)",
                "swlegende.bananen.remove - Bananen entfernen (/bananen remove <Spieler> <Anzahl>)",
                "swlegende.bananen.* - Vollzugriff auf Bananen-Verwaltung",
                "swlegende.scoreboard.reload - Scoreboard live neu laden (/scoreboard reload)",
                "swlegende.scoreboard.* - Vollzugriff auf Scoreboard-Verwaltung",
                "swlegende.nick.use - Nick-System nutzen (/nick, /unnick, Hotbar-Slot 7)",
                "swlegende.nick.custom - Freien Wunsch-Nickname wählen (/nick <Name>)",
                "swlegende.nick.realname - Echten Spielernamen hinter Nick anzeigen (/realname <Nick>)",
                "swlegende.nick.* - Vollzugriff auf das Nick-System",
                "moderation.admin - Zugriff auf /moderation status & permissions",
                "moderation.reload - Konfiguration & Discord-Bot neu laden (/moderation reload)"
        );
    }
}

package de.swlegende.moderation.service;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.util.Permissions;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Erstellt und aktualisiert automatisch plugins/Permissions/permissions.txt
 * mit allen Permissions aller installierten Plugins auf SWLegende.de.
 */
public final class PermissionsExportService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");

    private final ProxyServer server;
    private final Path pluginsDir;
    private final Logger logger;

    public PermissionsExportService(ProxyServer server, Path dataDirectory, Logger logger) {
        this.server = server;
        Path parent = dataDirectory.toAbsolutePath().getParent();
        this.pluginsDir = parent != null ? parent : Path.of("plugins");
        this.logger = logger;
    }

    public void exportNow() {
        try {
            Path permDir = pluginsDir.resolve("Permissions");
            Files.createDirectories(permDir);
            Path outFile = permDir.resolve("permissions.txt");

            StringBuilder sb = new StringBuilder();
            String now = ZonedDateTime.now(ZoneId.of("Europe/Berlin")).format(TS_FMT);

            sb.append("================================================================================\n");
            sb.append("                   SWLegende.de - Alle Plugin-Permissions\n");
            sb.append("================================================================================\n");
            sb.append("Automatisch aktualisiert am: ").append(now).append(" (Europe/Berlin)\n");
            sb.append("Hinweis: Diese Datei wird bei jedem Serverstart und /moderation reload\n");
            sb.append("         automatisch aktualisiert.\n");
            sb.append("================================================================================\n\n");

            // 1. SWLegende Moderation (+ Build, Chatlog, Bananen, Scoreboard, Nick)
            sb.append("[1] SWLegende Moderation, Build, Chatlog, Bananen, Scoreboard & Nick\n");
            sb.append("--------------------------------------------------------------------------------\n");
            for (String line : Permissions.allDocumentedPermissions()) {
                sb.append("  ").append(line).append("\n");
            }
            sb.append("\n");

            // 2. SWLegende Wartung
            sb.append("[2] SWLegende Wartung (swlegende-wartung)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  swlegende.wartung.admin  - Wartungsmodus an-/ausschalten & verwalten (/wartung)\n");
            sb.append("  swlegende.wartung.bypass - Darf während Wartungsarbeiten dem Server beitreten\n\n");

            // 3. SWLegende Proxy
            sb.append("[3] SWLegende Proxy (swlegende-proxy)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  swlegende.admin - Zugriff auf SWLegendeProxy Admin-Befehle & Reload\n\n");

            // 4. SWLegende Lobby (Core, Tablist, Scoreboard)
            sb.append("[4] SWLegende Lobby (SWLegendeCore, SWLegendeTab, SWLegendeScoreboard)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  swlegende.scoreboard.reload - Scoreboard live neu laden (/scoreboard reload)\n");
            sb.append("  swlegende.scoreboard.*      - Vollzugriff auf Scoreboard-Verwaltung\n");
            sb.append("  (Lobby-Befehle /spawn, /hub, /lobby sind für alle Spieler freigegeben)\n\n");

            // 5. Spieler-Befehle (ohne Permission / für alle)
            sb.append("[5] Allgemeine Spieler-Befehle (keine Permission erforderlich)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  /playtime (/spielzeit, /pt) - Eigene Spielzeit anzeigen\n");
            sb.append("  /rang (/rank)               - Eigenen Rang & Ablaufzeit (Lifetime/Restzeit) anzeigen\n");
            sb.append("  /bananen (/coins, /bal)     - Eigenen Bananen-Kontostand anzeigen\n");
            sb.append("  /discord (/dc)              - Anklickbarer Discord-Invite-Link\n");
            sb.append("  /namemc (/nmc)              - Anklickbarer SWLegende.de NameMC-Link\n");
            sb.append("  /ping                       - Eigenen Ping anzeigen\n");
            sb.append("  /verify (/link, /ea)        - Account für swlegende.de/ea verknüpfen\n");
            sb.append("  /report <Spieler> [Grund]   - Spieler wegen Regelverstoß melden (GUI / Chat)\n\n");

            // 6. LuckPerms (Velocity)
            sb.append("[6] LuckPerms Velocity\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  luckperms.*              - Vollzugriff auf alle LuckPerms-Befehle (/lpv)\n");
            sb.append("  luckperms.user.*         - Benutzer-Rechte & Ränge verwalten\n");
            sb.append("  luckperms.group.*        - Gruppen & Ränge verwalten\n");
            sb.append("  luckperms.editor         - Web-Editor öffnen (/lpv editor)\n");
            sb.append("  luckperms.sync           - Sofortige Datenbank-Synchronisation (/lpv sync)\n");
            sb.append("  luckperms.reloadconfig   - LuckPerms-Konfiguration neu laden\n");
            sb.append("  luckperms.info           - LuckPerms-Statusinformationen anzeigen\n");
            sb.append("  luckperms.log.*          - LuckPerms-Aktionslogs einsehen\n\n");

            // 7. ViaVersion / ViaBackwards / MiniPlaceholders / PAPIProxyBridge
            sb.append("[7] ViaVersion, ViaBackwards, MiniPlaceholders & PAPIProxyBridge\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  viaversion.admin           - Zugriff auf /viaversion Admin-Befehle\n");
            sb.append("  miniplaceholders.command.* - Zugriff auf /miniplaceholders Befehle\n");
            sb.append("  papiproxybridge.admin      - Zugriff auf PAPIProxyBridge Admin-Befehle\n\n");

            // 8. Velocity Standard-Permissions
            sb.append("[8] Velocity Proxy Standard-Befehle\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  velocity.command.server   - Server wechseln (/server)\n");
            sb.append("  velocity.command.glist    - Online-Spielerliste anzeigen (/glist)\n");
            sb.append("  velocity.command.plugins  - Geladene Proxy-Plugins anzeigen (/velocity plugins)\n");
            sb.append("  velocity.command.reload   - Velocity-Konfiguration neu laden (/velocity reload)\n");
            sb.append("  velocity.command.dump     - Velocity-Diagnose-Dump erstellen (/velocity dump)\n");
            sb.append("  velocity.command.shutdown - Proxy herunterfahren (/shutdown)\n\n");

            // 9. Aktuell geladene Plugins (automatisch erkannt)
            sb.append("[9] Aktuell installierte Proxy-Plugins (automatisch erkannt)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            List<PluginDescription> plugins = new ArrayList<>();
            for (PluginContainer container : server.getPluginManager().getPlugins()) {
                plugins.add(container.getDescription());
            }
            plugins.sort(Comparator.comparing(PluginDescription::getId));
            for (PluginDescription desc : plugins) {
                String name = desc.getName().orElse(desc.getId());
                String ver = desc.getVersion().orElse("?");
                sb.append("  - ").append(name).append(" (id=").append(desc.getId()).append(", v").append(ver).append(")\n");
            }

            Files.writeString(outFile, sb.toString(), StandardCharsets.UTF_8);
            logger.info("Permissions-Übersicht aktualisiert: {}", outFile);

            exportRecommendedPermissions(permDir, now);
        } catch (Exception ex) {
            logger.warn("Konnte plugins/Permissions/permissions.txt nicht schreiben: {}", ex.getMessage());
        }
    }

    private void exportRecommendedPermissions(Path permDir, String now) {
        try {
            Path recFile = permDir.resolve("recommended-permissions.txt");
            StringBuilder sb = new StringBuilder();

            sb.append("================================================================================\n");
            sb.append("           SWLegende.de - Empfohlene Permissions pro LuckPerms-Rang\n");
            sb.append("================================================================================\n");
            sb.append("Automatisch aktualisiert am: ").append(now).append(" (Europe/Berlin)\n");
            sb.append("Hinweis: Alle Befehle darunter kannst du direkt in Minecraft/Konsole kopieren.\n");
            sb.append("         Die LuckPerms-Rang-Hierarchie (Weight) schützt automatisch höhere Ränge\n");
            sb.append("         vor /ban, /mute und /kick durch niedrigere Ränge!\n");
            sb.append("================================================================================\n\n");

            sb.append("[1] default (Spieler) - Weight: 1\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  (Keine speziellen Permissions nötig — /playtime, /rang, /bananen, /discord,\n");
            sb.append("   /namemc, /ping, /verify, /report und /spawn sind automatisch für alle freigeschaltet.)\n\n");

            sb.append("[2] monster - Weight: 91\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  (Cosmetic-/Rang-Vorteile, noch kein /nick)\n\n");

            sb.append("[3] monster+ / media / famous - Weight: 92 / 93 / 94\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Permissions:\n");
            sb.append("    - swlegende.nick.use          (/nick, /unnick, Hotbar-Slot 7 Item)\n");
            sb.append("  LuckPerms-Befehle:\n");
            sb.append("    /lpv group monster+ permission set swlegende.nick.use true\n");
            sb.append("    /lpv group media permission set swlegende.nick.use true\n");
            sb.append("    /lpv group famous permission set swlegende.nick.use true\n\n");

            sb.append("[4] content - Weight: 95\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Permissions:\n");
            sb.append("    - swlegende.nick.use          (Nick-System nutzen)\n");
            sb.append("    - build.use                   (Build-Modus in der Lobby /build)\n");
            sb.append("    - swlegende.wartung.bypass    (Während Wartungen joinen)\n");
            sb.append("  LuckPerms-Befehle:\n");
            sb.append("    /lpv group content permission set swlegende.nick.use true\n");
            sb.append("    /lpv group content permission set build.use true\n");
            sb.append("    /lpv group content permission set swlegende.wartung.bypass true\n\n");

            sb.append("[5] moderator (Mod) - Weight: 96\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Permissions:\n");
            sb.append("    - moderation.ban              (/ban)\n");
            sb.append("    - moderation.ban.reason.*     (Alle Ban-Gründe)\n");
            sb.append("    - moderation.mute             (/mute)\n");
            sb.append("    - moderation.mute.reason.*    (Alle Mute-Gründe)\n");
            sb.append("    - moderation.unban            (Entbannen /unban)\n");
            sb.append("    - moderation.unmute           (Entmuten /unmute)\n");
            sb.append("    - moderation.kick             (/kick)\n");
            sb.append("    - moderation.shorten.mute     (Mutes verkürzen /shorten mute)\n");
            sb.append("    - moderation.check            (Strafen prüfen /check)\n");
            sb.append("    - moderation.history          (Strafverlauf in /check)\n");
            sb.append("    - moderation.notify           (Team-Benachrichtigungen /notify)\n");
            sb.append("    - moderation.chatlog          (24h-Chatlog /chatlog)\n");
            sb.append("    - moderation.report.see       (Reports sehen & /reports)\n");
            sb.append("    - moderation.report.manage    (Reports ingame bearbeiten)\n");
            sb.append("    - swlegende.nick.use          (Nick-System nutzen)\n");
            sb.append("    - swlegende.nick.realname     (Echten Spieler hinter Nick sehen /realname)\n");
            sb.append("    - swlegende.wartung.bypass    (Während Wartungen joinen — KEIN Wartung-Admin)\n");
            sb.append("  LuckPerms-Befehle:\n");
            sb.append("    /lpv group moderator permission set moderation.ban true\n");
            sb.append("    /lpv group moderator permission set moderation.ban.reason.* true\n");
            sb.append("    /lpv group moderator permission set moderation.mute true\n");
            sb.append("    /lpv group moderator permission set moderation.mute.reason.* true\n");
            sb.append("    /lpv group moderator permission set moderation.unban true\n");
            sb.append("    /lpv group moderator permission set moderation.unmute true\n");
            sb.append("    /lpv group moderator permission set moderation.kick true\n");
            sb.append("    /lpv group moderator permission set moderation.shorten.mute true\n");
            sb.append("    /lpv group moderator permission set moderation.check true\n");
            sb.append("    /lpv group moderator permission set moderation.history true\n");
            sb.append("    /lpv group moderator permission set moderation.notify true\n");
            sb.append("    /lpv group moderator permission set moderation.chatlog true\n");
            sb.append("    /lpv group moderator permission set moderation.report.see true\n");
            sb.append("    /lpv group moderator permission set moderation.report.manage true\n");
            sb.append("    /lpv group moderator permission set swlegende.nick.use true\n");
            sb.append("    /lpv group moderator permission set swlegende.nick.realname true\n");
            sb.append("    /lpv group moderator permission set swlegende.wartung.bypass true\n\n");

            sb.append("[6] seniormoderator (SrMod) - Weight: 97\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Empfehlung: Erbt von moderator (/lpv group seniormoderator parent add moderator)\n");
            sb.append("  Zusätzliche Permissions:\n");
            sb.append("    - moderation.ban.custom       (Custom-Bans /ban <Spieler> custom <Dauer> <Grund>)\n");
            sb.append("    - moderation.mute.custom      (Custom-Mutes /mute <Spieler> custom <Dauer> <Grund>)\n");
            sb.append("    - moderation.shorten.*        (Bans & Mutes verkürzen)\n");
            sb.append("    - moderation.ban.bypass       (Schutz vor Bans)\n");
            sb.append("    - moderation.mute.bypass      (Schutz vor Mutes)\n");
            sb.append("    - moderation.kick.bypass      (Schutz vor Kicks)\n");
            sb.append("    - moderation.report.bypass    (Schutz vor /report)\n");
            sb.append("    - swlegende.wartung.bypass    (Während Wartungen joinen — jedes Teammitglied)\n");
            sb.append("    - swlegende.wartung.admin     (Wartungsmodus an-/ausschalten /wartung)\n");
            sb.append("    - velocity.command.glist      (Online-Spielerliste /glist)\n");
            sb.append("    - velocity.command.server     (Server wechseln /server)\n");
            sb.append("  LuckPerms-Befehle:\n");
            sb.append("    /lpv group seniormoderator parent add moderator\n");
            sb.append("    /lpv group seniormoderator permission set moderation.ban.custom true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.mute.custom true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.shorten.* true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.ban.bypass true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.mute.bypass true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.kick.bypass true\n");
            sb.append("    /lpv group seniormoderator permission set moderation.report.bypass true\n");
            sb.append("    /lpv group seniormoderator permission set swlegende.wartung.bypass true\n");
            sb.append("    /lpv group seniormoderator permission set swlegende.wartung.admin true\n");
            sb.append("    /lpv group seniormoderator permission set velocity.command.glist true\n");
            sb.append("    /lpv group seniormoderator permission set velocity.command.server true\n\n");

            sb.append("[7] developer (Dev) - Weight: 98\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Permissions:\n");
            sb.append("    - swlegende.wartung.admin     (Wartungsmodus verwalten)\n");
            sb.append("    - swlegende.wartung.bypass    (Während Wartungen joinen)\n");
            sb.append("    - swlegende.scoreboard.*      (Scoreboard live neu laden /scoreboard reload)\n");
            sb.append("    - swlegende.bananen.*         (Bananen-Verwaltung zum Testen)\n");
            sb.append("    - swlegende.nick.*            (Inkl. /nick <Wunschname> & /realname)\n");
            sb.append("    - build.use / build.others    (Build-Modus)\n");
            sb.append("    - moderation.check / history / notify / reload\n");
            sb.append("    - viaversion.admin / velocity.command.plugins / velocity.command.server / glist\n");
            sb.append("  LuckPerms-Befehle:\n");
            sb.append("    /lpv group developer permission set swlegende.wartung.admin true\n");
            sb.append("    /lpv group developer permission set swlegende.wartung.bypass true\n");
            sb.append("    /lpv group developer permission set swlegende.scoreboard.* true\n");
            sb.append("    /lpv group developer permission set swlegende.bananen.* true\n");
            sb.append("    /lpv group developer permission set swlegende.nick.* true\n");
            sb.append("    /lpv group developer permission set build.use true\n");
            sb.append("    /lpv group developer permission set build.others true\n");
            sb.append("    /lpv group developer permission set moderation.check true\n");
            sb.append("    /lpv group developer permission set moderation.history true\n");
            sb.append("    /lpv group developer permission set moderation.notify true\n");
            sb.append("    /lpv group developer permission set moderation.reload true\n");
            sb.append("    /lpv group developer permission set viaversion.admin true\n");
            sb.append("    /lpv group developer permission set velocity.command.plugins true\n");
            sb.append("    /lpv group developer permission set velocity.command.server true\n");
            sb.append("    /lpv group developer permission set velocity.command.glist true\n\n");

            sb.append("[8] administrator (Admin) - Weight: 99\n");
            sb.append("--------------------------------------------------------------------------------\n");
            sb.append("  Permissions:\n");
            sb.append("    - *                           (Vollzugriff auf alle Plugins & Befehle,\n");
            sb.append("                                   inkl. swlegende.nick.custom, moderation.*,\n");
            sb.append("                                   swlegende.bananen.*, luckperms.*, wartung)\n");
            sb.append("  LuckPerms-Befehl:\n");
            sb.append("    /lpv group administrator permission set * true\n");

            Files.writeString(recFile, sb.toString(), StandardCharsets.UTF_8);
            logger.info("Empfohlene Rang-Permissions aktualisiert: {}", recFile);
        } catch (Exception ex) {
            logger.warn("Konnte plugins/Permissions/recommended-permissions.txt nicht schreiben: {}", ex.getMessage());
        }
    }
}

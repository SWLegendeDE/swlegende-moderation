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
            sb.append("  /verify (/link, /ea)        - Account für swlegende.de/ea verknüpfen\n\n");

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
        } catch (Exception ex) {
            logger.warn("Konnte plugins/Permissions/permissions.txt nicht schreiben: {}", ex.getMessage());
        }
    }
}

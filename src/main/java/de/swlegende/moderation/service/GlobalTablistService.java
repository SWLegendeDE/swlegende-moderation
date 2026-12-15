package de.swlegende.moderation.service;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.player.TabList;
import com.velocitypowered.api.proxy.player.TabListEntry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Globaler Netzwerk-Tablist-Sync auf Velocity:
 * - Zeigt in der Tablist ALLE Spieler auf dem gesamten Netzwerk an, egal auf welcher Lobby oder in welcher Runde sie sind.
 * - Aktualisiert Header & Footer mit der echten globalen Spielerzahl (server.getPlayerCount()).
 */
public final class GlobalTablistService {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final Object plugin;
    private final ProxyServer server;
    private final Map<UUID, Set<UUID>> injectedEntries = new ConcurrentHashMap<>();

    public GlobalTablistService(Object plugin, ProxyServer server) {
        this.plugin = plugin;
        this.server = server;
    }

    public void register() {
        server.getEventManager().register(plugin, this);
        server.getScheduler()
                .buildTask(plugin, this::syncAll)
                .delay(1, TimeUnit.SECONDS)
                .repeat(1, TimeUnit.SECONDS)
                .schedule();
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        server.getScheduler()
                .buildTask(plugin, this::syncAll)
                .delay(350, TimeUnit.MILLISECONDS)
                .schedule();
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID leftUuid = event.getPlayer().getUniqueId();
        injectedEntries.remove(leftUuid);
        for (Player viewer : server.getAllPlayers()) {
            if (!viewer.isActive() || viewer.getUniqueId().equals(leftUuid)) {
                continue;
            }
            Set<UUID> viewerSet = injectedEntries.get(viewer.getUniqueId());
            if (viewerSet != null && viewerSet.remove(leftUuid)) {
                viewer.getTabList().removeEntry(leftUuid);
            }
        }
        server.getScheduler()
                .buildTask(plugin, this::syncAll)
                .delay(150, TimeUnit.MILLISECONDS)
                .schedule();
    }

    private void syncAll() {
        Collection<Player> allPlayers = server.getAllPlayers();
        int totalOnline = allPlayers.size();
        Set<UUID> onlineUuids = new HashSet<>(totalOnline * 2);
        for (Player p : allPlayers) {
            onlineUuids.add(p.getUniqueId());
        }

        for (Player viewer : allPlayers) {
            if (!viewer.isActive()) {
                continue;
            }
            String viewerServer = getServerName(viewer);

            // 1. Globalen Header & Footer mit echter Netzwerk-Spielerzahl setzen
            Component header = MM.deserialize(
                    "\n<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient>\n"
                            + "<gray>Online auf dem Netzwerk: <green><bold>" + totalOnline + "</bold> "
                            + "<dark_gray>• <gray>Server: <yellow>" + MessageService.escapeMiniMessage(viewerServer) + "\n"
            );
            Component footer = MM.deserialize(
                    "\n<gray>Discord: <gradient:#5865F2:#8EA1E1>discord.swlegende.de</gradient> "
                            + "<dark_gray>• <gray>Web: <yellow>swlegende.de\n"
            );
            viewer.sendPlayerListHeaderAndFooter(header, footer);

            // 2. Alle Spieler von ANDEREN Servern (andere Lobby / Runde) in die Tablist einfügen
            TabList tabList = viewer.getTabList();
            Set<UUID> tracked = injectedEntries.computeIfAbsent(viewer.getUniqueId(), k -> ConcurrentHashMap.newKeySet());

            // Offline-Spieler aus unseren injizierten Einträgen entfernen
            tracked.removeIf(uuid -> {
                if (!onlineUuids.contains(uuid)) {
                    tabList.removeEntry(uuid);
                    return true;
                }
                return false;
            });

            for (Player other : allPlayers) {
                UUID otherUuid = other.getUniqueId();
                if (otherUuid.equals(viewer.getUniqueId())) {
                    continue;
                }
                String otherServer = getServerName(other);
                if (otherServer.equalsIgnoreCase(viewerServer)) {
                    // Gleicher Server -> Backend-Server verwaltet den Tablist-Eintrag (inkl. Team-Sortierung & Prefix)
                    tracked.remove(otherUuid);
                    continue;
                }

                Component displayName = MM.deserialize(
                        "<gray>" + MessageService.escapeMiniMessage(other.getUsername())
                                + " <dark_gray>[<yellow>" + MessageService.escapeMiniMessage(otherServer) + "<dark_gray>]"
                );
                int latency = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, other.getPing()));

                Optional<TabListEntry> existing = tabList.getEntry(otherUuid);
                if (existing.isPresent()) {
                    TabListEntry entry = existing.get();
                    entry.setDisplayName(displayName);
                    entry.setLatency(latency);
                    entry.setListed(true);
                } else {
                    TabListEntry entry = TabListEntry.builder()
                            .tabList(tabList)
                            .profile(other.getGameProfile())
                            .displayName(displayName)
                            .latency(latency)
                            .gameMode(0)
                            .listed(true)
                            .build();
                    tabList.addEntry(entry);
                }
                tracked.add(otherUuid);
            }
        }
    }

    private static String getServerName(Player player) {
        return player.getCurrentServer()
                .map(conn -> conn.getServerInfo().getName())
                .orElse("Netzwerk");
    }
}

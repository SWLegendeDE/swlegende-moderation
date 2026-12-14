package de.swlegende.report;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.scoreboard.Team;
import net.minestom.server.scoreboard.TeamManager;
import net.minestom.server.timer.TaskSchedule;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Stellt sicher, dass genickte Spieler in der Tablist immer exakt nach ihrem Fake-Rang
 * (9907_nick_mp = Monster+, 9908_nick_m = Monster, 9998_nick_def = Default) sortiert werden
 * und niemals in einem alten Team mit höherer Priorität hängenbleiben.
 */
public final class NickTablistFix {

    private static final Map<UUID, String> LAST_TEAM_MEMBER = new HashMap<>();

    private NickTablistFix() {
    }

    public static void register() {
        MinecraftServer.getSchedulerManager().scheduleTask(
                NickTablistFix::enforceTablistTeamIntegrity,
                TaskSchedule.millis(750L),
                TaskSchedule.millis(500L)
        );
        System.out.println("[SWLegende NickTablistFix] Tablist-Prioritäts-Fix für Nick-System aktiviert!");
    }

    private static void enforceTablistTeamIntegrity() {
        try {
            TeamManager tm = MinecraftServer.getTeamManager();
            if (tm == null) {
                return;
            }
            Collection<Player> players = MinecraftServer.getConnectionManager().getOnlinePlayers();
            if (players.isEmpty()) {
                LAST_TEAM_MEMBER.clear();
                return;
            }

            Collection<Team> allTeams = tm.getTeams();
            for (Player player : players) {
                if (!player.isOnline()) {
                    continue;
                }
                Team currentTeam = player.getTeam();
                if (currentTeam == null) {
                    continue;
                }

                String currentName = player.getUsername();
                String currentTeamName = currentTeam.getTeamName();

                // 1. Falls der Spielername (z.B. nach /nick) noch in einem ANDEREN Team steht, dort entfernen
                for (Team other : allTeams) {
                    if (other != currentTeam && other.getMembers().contains(currentName)) {
                        other.removeMember(currentName);
                    }
                }

                // 2. Sicherstellen, dass der aktuelle (ggf. genickte) Spielername im aktiven Team enthalten ist
                if (!currentTeam.getMembers().contains(currentName)) {
                    currentTeam.addMember(currentName);
                }

                // 3. Falls sich der Spielername geändert hat (z.B. Nick <-> Realname), alten Eintrag aus Nick-Teams aufräumen
                String prevState = LAST_TEAM_MEMBER.put(player.getUuid(), currentTeamName + "|" + currentName);
                if (prevState != null && !prevState.equals(currentTeamName + "|" + currentName)) {
                    int sep = prevState.indexOf('|');
                    if (sep > 0) {
                        String oldTeamName = prevState.substring(0, sep);
                        String oldMemberName = prevState.substring(sep + 1);
                        if (!oldMemberName.equals(currentName)) {
                            Team oldTeam = tm.getTeam(oldTeamName);
                            if (oldTeam != null && oldTeam.getMembers().contains(oldMemberName)) {
                                // Nur entfernen, wenn kein anderer Online-Spieler genau diesen Namen nutzt
                                boolean usedByOther = false;
                                for (Player p2 : players) {
                                    if (!p2.getUuid().equals(player.getUuid()) && p2.getUsername().equalsIgnoreCase(oldMemberName)) {
                                        usedByOther = true;
                                        break;
                                    }
                                }
                                if (!usedByOther) {
                                    oldTeam.removeMember(oldMemberName);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}

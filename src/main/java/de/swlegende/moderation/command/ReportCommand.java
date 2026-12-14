package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.config.ReportReasonTemplate;
import de.swlegende.moderation.service.ReportService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /report <Spieler>         -> Öffnet das Report-GUI (oder farbiges Auswahlmenü)
 * /report <Spieler> <Grund> -> Meldet einen Spieler direkt mit einem Grund
 *
 * Keine Permission erforderlich — jeder Spieler kann /report nutzen!
 */
public class ReportCommand implements SimpleCommand {

    private final ProxyServer server;
    private final ConfigManager config;
    private final ReportService reportService;

    public ReportCommand(ProxyServer server, ConfigManager config, ReportService reportService) {
        this.server = server;
        this.config = config;
        this.reportService = reportService;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(reportService.reportPrefixed("<red>Dieser Befehl kann nur von Spielern ingame ausgeführt werden."));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length == 0) {
            player.sendMessage(reportService.reportPrefixed("<gray>Nutze: <aqua>/report <Spieler> <dark_gray>[<yellow>Grund<dark_gray>]"));
            return;
        }

        String targetName = args[0];
        if (args.length == 1) {
            reportService.openReportMenuAsync(player, targetName);
            return;
        }

        String reasonArg = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
        reportService.submitReportAsync(player, targetName, reasonArg);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        String selfName = invocation.source() instanceof Player p ? p.getUsername() : "";

        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            return server.getAllPlayers().stream()
                    .map(Player::getUsername)
                    .filter(name -> !name.equalsIgnoreCase(selfName))
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }

        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (ReportReasonTemplate r : config.getReportReasons().values()) {
                if (r.key().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(r.key());
                }
            }
            return out;
        }

        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        // Jeder Spieler darf /report ausführen — keine Permission nötig!
        return true;
    }
}

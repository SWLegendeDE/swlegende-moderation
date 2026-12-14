package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ReportService;
import de.swlegende.moderation.util.Permissions;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Team-Befehl zur Einsicht und Verwaltung von Reports ingame:
 * - /reports                    -> Offene Reports anzeigen (moderation.report.see)
 * - /reports accept <ID> [Notiz] -> Report annehmen (moderation.report.manage)
 * - /reports deny <ID> [Notiz]   -> Report ablehnen (moderation.report.manage)
 */
public class ReportsCommand implements SimpleCommand {

    private final ReportService reportService;
    private final MessageService messages;

    public ReportsCommand(ReportService reportService, MessageService messages) {
        this.reportService = reportService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.canSeeReports(source)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            reportService.listOpenReportsAsync(source);
            return;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("accept") || sub.equals("deny")) {
            if (!Permissions.canManageReports(source)) {
                source.sendMessage(messages.noPermission());
                return;
            }
            if (args.length < 2) {
                source.sendMessage(reportService.reportPrefixed("<gray>Nutze: <aqua>/reports " + sub + " <ID> <dark_gray>[<yellow>Notiz<dark_gray>]"));
                return;
            }
            long reportId;
            try {
                reportId = Long.parseLong(args[1].replace("#", "").trim());
            } catch (NumberFormatException ex) {
                source.sendMessage(reportService.reportPrefixed("<red>Ungültige Report-ID: <yellow>" + MessageService.escapeMiniMessage(args[1])));
                return;
            }
            String note = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : null;
            reportService.closeReportIngameAsync(source, reportId, sub.equals("accept"), note);
            return;
        }

        source.sendMessage(reportService.reportPrefixed("<gray>Nutze: <aqua>/reports <dark_gray>| <aqua>/reports accept <ID> <dark_gray>| <aqua>/reports deny <ID>"));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.canSeeReports(source)) {
            return List.of();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
            List<String> options = Permissions.canManageReports(source)
                    ? List.of("list", "accept", "deny")
                    : List.of("list");
            return options.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        return List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.canSeeReports(invocation.source());
    }
}

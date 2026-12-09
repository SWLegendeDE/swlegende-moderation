package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.service.MessageService;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /namemc [Spieler] (Alias: /nmc) - Sendet einen anklickbaren NameMC-Profil-Link.
 */
public class NameMcCommand implements SimpleCommand {

    private static final String BRAND_PREFIX =
            "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final ProxyServer server;
    private final MessageService messages;

    public NameMcCommand(ProxyServer server, MessageService messages) {
        this.server = server;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        String targetName;
        if (args.length == 0 || args[0].isBlank()) {
            if (!(source instanceof Player p)) {
                source.sendMessage(messages.error("Verwendung: /namemc <Spieler>"));
                return;
            }
            targetName = p.getUsername();
        } else {
            targetName = args[0].trim();
            if (!targetName.matches("[a-zA-Z0-9_]{1,16}")) {
                source.sendMessage(messages.error("Bitte gib einen gültigen Minecraft-Namen an."));
                return;
            }
        }

        String encoded = URLEncoder.encode(targetName, StandardCharsets.UTF_8);
        String url = "https://de.namemc.com/profile/" + encoded;
        String safeName = MessageService.escapeMiniMessage(targetName);

        source.sendMessage(messages.parse(
                BRAND_PREFIX + "<gray>NameMC-Profil von <aqua>" + safeName + "<gray>: "
                        + "<hover:show_text:'<yellow>Klicke, um das NameMC-Profil zu öffnen'>"
                        + "<click:open_url:'" + url + "'>"
                        + "<yellow><bold><underlined>namemc.com/profile/" + safeName + "</underlined></bold>"
                        + "</click></hover>"
        ));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Player p : server.getAllPlayers()) {
                if (p.getUsername().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getUsername());
                }
            }
            return out;
        }
        return List.of();
    }
}

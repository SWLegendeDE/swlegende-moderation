package de.swlegende.moderation.command;

import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.service.MessageService;

/**
 * /namemc (Alias: /nmc) - Sendet den anklickbaren NameMC-Server-Link von SWLegende.de.
 */
public class NameMcCommand implements SimpleCommand {

    private static final String NAMEMC_SERVER_URL = "https://de.namemc.com/server/swlegende.de";
    private static final String BRAND_PREFIX =
            "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final MessageService messages;

    public NameMcCommand(MessageService messages) {
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        invocation.source().sendMessage(messages.parse(
                BRAND_PREFIX + "<gray>Unser Server auf NameMC: "
                        + "<hover:show_text:'<yellow>Klicke, um SWLegende.de auf NameMC zu öffnen'>"
                        + "<click:open_url:'" + NAMEMC_SERVER_URL + "'>"
                        + "<yellow>namemc.com/server/swlegende.de"
                        + "</click></hover>"
        ));
    }
}

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.service.MessageService;

/**
 * /discord (Alias: /dc) - Zeigt den anklickbaren SWLegende.de Discord-Link an.
 */
public class DiscordCommand implements SimpleCommand {

    private static final String DISCORD_URL = "https://dc.swlegende.de";
    private static final String BRAND_PREFIX =
            "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";

    private final MessageService messages;

    public DiscordCommand(MessageService messages) {
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        invocation.source().sendMessage(messages.parse(
                BRAND_PREFIX + "<gray>Tritt unserem Discord bei: "
                        + "<hover:show_text:'<yellow>Klicke, um den Discord-Server zu öffnen'>"
                        + "<click:open_url:'" + DISCORD_URL + "'>"
                        + "<#5865F2><bold><underlined>dc.swlegende.de</underlined></bold>"
                        + "</click></hover>"
        ));
    }
}

package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.service.MessageService;
import org.slf4j.Logger;

import java.sql.SQLException;
import java.util.concurrent.ExecutorService;

/**
 * /verify (Aliases: /link, /ea)
 * Erzeugt einen 6-stelligen Einmal-Code, um den Minecraft-Account auf www.swlegende.de/ea zu verknüpfen.
 */
public class VerifyCommand implements SimpleCommand {

    private final ConfigManager config;
    private final PunishmentRepository repository;
    private final MessageService messages;
    private final ExecutorService executor;
    private final Logger logger;

    public VerifyCommand(
            ConfigManager config,
            PunishmentRepository repository,
            MessageService messages,
            ExecutorService executor,
            Logger logger
    ) {
        this.config = config;
        this.repository = repository;
        this.messages = messages;
        this.executor = executor;
        this.logger = logger;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof Player player)) {
            source.sendMessage(messages.error("Dieser Befehl kann nur von Spielern verwendet werden."));
            return;
        }

        executor.execute(() -> {
            try {
                String code = repository.createOrRefreshVerifyCode(
                        player.getUniqueId(),
                        player.getUsername(),
                        15L * 60_000L
                );
                String portalUrl = "https://swlegende.de/ea";
                String brandPrefix = "<gradient:#00E676:#00BCD4><bold>SWLegende.de</bold></gradient> <dark_gray>»</dark_gray> ";
                player.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
                player.sendMessage(messages.parse(brandPrefix + "<gray>Account-Verknüpfung für <yellow>swlegende.de/ea</yellow>"));
                player.sendMessage(messages.parse(
                        "<gray>Dein Code: <green><bold><click:copy_to_clipboard:'" + code + "'>"
                                + code + "</click></bold></green> <dark_gray>(Klicken zum Kopieren • 15 Min gültig)"
                ));
                player.sendMessage(messages.parse(
                        "<gray>Portal öffnen: <yellow><click:open_url:'" + portalUrl + "'>swlegende.de/ea</click></yellow>"
                ));
                player.sendMessage(messages.parse("<dark_gray><strikethrough>                                        </strikethrough>"));
            } catch (SQLException ex) {
                logger.error("Fehler beim Erstellen eines Verify-Codes für {}", player.getUsername(), ex);
                player.sendMessage(messages.error("Fehler beim Erstellen des Verifizierungscodes."));
            }
        });
    }
}

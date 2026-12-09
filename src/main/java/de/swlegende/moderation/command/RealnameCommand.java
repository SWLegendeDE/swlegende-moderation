package de.swlegende.moderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.NickService;
import de.swlegende.moderation.util.Permissions;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /realname <Nickname> — Moderationsbefehl, der den echten Spieler hinter einem aktiven Nickname anzeigt.
 */
public class RealnameCommand implements SimpleCommand {

    private static final String NICK_PREFIX = "<gradient:#38BDF8:#7DD3FC>Nick</gradient> <dark_gray>»</dark_gray> ";

    private final NickService nickService;
    private final MessageService messages;

    public RealnameCommand(NickService nickService, MessageService messages) {
        this.nickService = nickService;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!Permissions.canUseRealname(source)) {
            source.sendMessage(messages.noPermission());
            return;
        }

        String[] args = invocation.arguments();
        if (args.length < 1 || args[0].isBlank()) {
            source.sendMessage(messages.parse(NICK_PREFIX + "<gray>Nutze: <aqua>/realname <Nickname>"));
            return;
        }

        String query = args[0].trim();
        Optional<NickService.NickSession> found = nickService.findByNickname(query);
        if (found.isEmpty()) {
            source.sendMessage(messages.parse(
                    NICK_PREFIX + "<#FF6B6B>Kein aktiver Spieler ist aktuell als <yellow>"
                            + MessageService.escapeMiniMessage(query) + " <#FF6B6B>genickt."
            ));
            return;
        }

        NickService.NickSession session = found.get();
        String capeInfo = session.rareCape() ? "<gold>Ja" : "<gray>Nein";
        source.sendMessage(messages.parse(
                NICK_PREFIX + "<gray>Nickname: " + session.coloredNick()
                        + " <dark_gray>[" + session.displayRank() + "<dark_gray>]\n"
                        + NICK_PREFIX + "<gray>Echter Spieler: <green>" + MessageService.escapeMiniMessage(session.realName())
                        + " <dark_gray>(<gray>" + session.realUuid() + "<dark_gray>)\n"
                        + NICK_PREFIX + "<gray>Seltenes Cape: " + capeInfo
        ));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (!Permissions.canUseRealname(invocation.source())) {
            return Collections.emptyList();
        }
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            return nickService.getActiveNicknames().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return Collections.emptyList();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return Permissions.canUseRealname(invocation.source());
    }
}

package de.swlegende.moderation.service;

import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.config.ReasonTemplate;
import de.swlegende.moderation.model.Punishment;
import de.swlegende.moderation.util.DurationUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.List;
import java.util.Map;

/**
 * Erzeugt alle formatierten MiniMessage-Komponenten (Prefix, Grundlisten, Ban-Screen, Mute-Chat, Notify).
 */
public class MessageService {

    private final ConfigManager config;
    private final MiniMessage mm = MiniMessage.miniMessage();

    public MessageService(ConfigManager config) {
        this.config = config;
    }

    public Component parse(String miniMessage) {
        return mm.deserialize(miniMessage);
    }

    public Component prefixed(String miniMessageBody) {
        return mm.deserialize(config.getPrefix() + miniMessageBody);
    }

    public Component error(String text) {
        return prefixed("<red>" + escapeMiniMessage(text));
    }

    public Component success(String text) {
        return prefixed("<green>" + escapeMiniMessage(text));
    }

    public Component info(String text) {
        return prefixed("<gray>" + escapeMiniMessage(text));
    }

    public Component noPermission() {
        return prefixed("<red>Dazu hast du keine Berechtigung.");
    }

    /**
     * Formatiert eine einzelne Zeile der /ban oder /mute Grundliste (wie auf Screenshot 1 & 2)
     * inklusive Klick-Vorschlag und Hover-Tooltip.
     */
    public Component formatReasonEntry(ReasonTemplate template, String commandBase) {
        String raw = config.getReasonEntryFormat()
                .replace("{id}", String.valueOf(template.id()))
                .replace("{reason}", escapeMiniMessage(template.name()))
                .replace("{duration}", escapeMiniMessage(template.formattedDuration()));

        return mm.deserialize(raw)
                .hoverEvent(HoverEvent.showText(mm.deserialize(
                        "<gray>Klicke, um <aqua>/" + commandBase + " <Spieler> " + template.id() + "</aqua> vorzubereiten\n"
                                + "<gray>Grund: <#FF6B6B>" + escapeMiniMessage(template.name()) + "\n"
                                + "<gray>Dauer: <yellow>" + escapeMiniMessage(template.formattedDuration())
                )))
                .clickEvent(ClickEvent.suggestCommand("/" + commandBase + "  " + template.id()));
    }

    public Component banUsage() {
        return mm.deserialize(config.getBanUsage());
    }

    public Component muteUsage() {
        return mm.deserialize(config.getMuteUsage());
    }

    /**
     * Erzeugt den vollständigen Ban-Screen (Disconnect-Screen) mit durchgestrichenen Linien,
     * grün-türkisem Gradient "swlegende.de", Dauer/Restzeit, Grund, Ban-ID und EA-Link.
     */
    public Component buildBanScreen(Punishment punishment, long nowMillis) {
        return buildBanScreen(punishment, nowMillis, null);
    }

    public Component buildBanScreen(Punishment punishment, long nowMillis, String verifyCode) {
        List<String> lines = punishment.isPermanent()
                ? config.getBanScreenPermanent()
                : config.getBanScreenTemporary();

        String duration = DurationUtil.formatDuration(punishment.durationMillis());
        String remaining = DurationUtil.formatRemaining(punishment.expiresAt(), nowMillis);

        List<String> effectiveLines = lines;
        if (verifyCode != null && !verifyCode.isBlank()) {
            effectiveLines = new java.util.ArrayList<>(lines);
            int insertIdx = Math.max(0, effectiveLines.size() - 1);
            effectiveLines.add(insertIdx, "<gray>Verifizierungscode: <green><bold>" + escapeMiniMessage(verifyCode) + "</bold></green>");
        }

        return joinLines(effectiveLines, Map.of(
                "{prefix}", config.getPrefix(),
                "{id}", String.valueOf(punishment.id()),
                "{reason}", escapeMiniMessage(punishment.reason()),
                "{duration}", escapeMiniMessage(duration),
                "{remaining}", escapeMiniMessage(remaining),
                "{appeal_url}", escapeMiniMessage(config.getAppealUrl()),
                "{actor}", escapeMiniMessage(punishment.actorName()),
                "{target}", escapeMiniMessage(punishment.targetName())
        ));
    }

    /**
     * Erzeugt die Chat-Nachricht für gemutete Spieler (bei Vergabe und jedem Chat-Versuch).
     */
    public Component buildMuteMessage(Punishment punishment, long nowMillis) {
        List<String> lines = config.getMuteMessage();
        String duration = DurationUtil.formatDuration(punishment.durationMillis());
        String remaining = DurationUtil.formatRemaining(punishment.expiresAt(), nowMillis);

        return joinLines(lines, Map.of(
                "{prefix}", config.getPrefix(),
                "{id}", String.valueOf(punishment.id()),
                "{reason}", escapeMiniMessage(punishment.reason()),
                "{duration}", escapeMiniMessage(duration),
                "{remaining}", escapeMiniMessage(remaining),
                "{appeal_url}", escapeMiniMessage(config.getAppealUrl()),
                "{actor}", escapeMiniMessage(punishment.actorName()),
                "{target}", escapeMiniMessage(punishment.targetName())
        ));
    }

    /**
     * Erzeugt den Kick-Screen im gleichen Design wie der Ban-Screen (SWLegende.de Gradient + Grund).
     */
    public Component buildKickScreen(String targetName, String actorName, String reason) {
        return joinLines(config.getKickScreen(), Map.of(
                "{prefix}", config.getPrefix(),
                "{reason}", escapeMiniMessage(reason),
                "{actor}", escapeMiniMessage(actorName),
                "{target}", escapeMiniMessage(targetName),
                "{appeal_url}", escapeMiniMessage(config.getAppealUrl())
        ));
    }

    public Component buildKickNotifyMessage(String targetName, String actorName, String reason) {
        String template = config.getNotifyMessage(
                "kick",
                "{prefix}<aqua>{actor} <gray>hat <yellow>{target} <gray>gekickt <dark_gray>[<#FF6B6B>{reason}<dark_gray>]"
        );
        String resolved = template
                .replace("{prefix}", config.getPrefix())
                .replace("{actor}", escapeMiniMessage(actorName))
                .replace("{target}", escapeMiniMessage(targetName))
                .replace("{reason}", escapeMiniMessage(reason));
        return mm.deserialize(resolved);
    }

    /**
     * Erzeugt eine Team-Benachrichtigung für /notify on.
     */
    public Component buildNotifyMessage(String typeKey, String fallback, Punishment punishment, String actorName) {
        String template = config.getNotifyMessage(typeKey, fallback);
        String resolved = template
                .replace("{prefix}", config.getPrefix())
                .replace("{actor}", escapeMiniMessage(actorName))
                .replace("{target}", escapeMiniMessage(punishment.targetName()))
                .replace("{reason}", escapeMiniMessage(punishment.reason()))
                .replace("{duration}", escapeMiniMessage(DurationUtil.formatDuration(punishment.durationMillis())))
                .replace("{id}", String.valueOf(punishment.id()));
        return mm.deserialize(resolved);
    }

    private Component joinLines(List<String> lines, Map<String, String> placeholders) {
        Component result = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                line = line.replace(entry.getKey(), entry.getValue());
            }
            result = result.append(mm.deserialize(line));
            if (i < lines.size() - 1) {
                result = result.append(Component.newline());
            }
        }
        return result;
    }

    public static String escapeMiniMessage(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("<", "\\<");
    }
}

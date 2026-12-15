package de.swlegende.moderation.model;

import java.util.Locale;
import java.util.UUID;

/**
 * Datenmodell für einen Spieler-Report (inkl. gespeicherter Skin- & Namens-Beweise zum Report-Zeitpunkt).
 */
public record PlayerReport(
        long id,
        UUID targetUuid,
        String targetName,
        UUID reporterUuid,
        String reporterName,
        String reason,
        String serverName,
        String status,
        Long claimedById,
        String claimedByName,
        String decisionType,
        String decisionNote,
        String discordThreadId,
        String discordMessageId,
        long createdAt,
        long updatedAt,
        String evidenceName,
        String evidenceSkinUrl,
        String evidenceSkinModel,
        String evidenceSkinPng
) {
    public boolean isOpen() {
        return "OPEN".equalsIgnoreCase(status);
    }

    public boolean isInProgress() {
        return "IN_PROGRESS".equalsIgnoreCase(status);
    }

    public boolean isClosed() {
        return "ACCEPTED".equalsIgnoreCase(status) || "DENIED".equalsIgnoreCase(status);
    }

    public boolean isSkinReport() {
        return reason != null && reason.toLowerCase(Locale.ROOT).contains("skin");
    }

    public boolean isNameReport() {
        return reason != null && reason.toLowerCase(Locale.ROOT).contains("name");
    }

    public String skinTextureHash() {
        if (evidenceSkinUrl == null || evidenceSkinUrl.isBlank()) {
            return null;
        }
        int idx = evidenceSkinUrl.lastIndexOf('/');
        if (idx >= 0 && idx + 1 < evidenceSkinUrl.length()) {
            return evidenceSkinUrl.substring(idx + 1).trim();
        }
        return null;
    }
}

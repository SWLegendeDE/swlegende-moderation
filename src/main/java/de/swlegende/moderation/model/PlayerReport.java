package de.swlegende.moderation.model;

import java.util.UUID;

/**
 * Datenmodell für einen Spieler-Report.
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
        long updatedAt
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
}

package de.swlegende.moderation.model;

import de.swlegende.moderation.util.DurationUtil;

import java.util.UUID;

public record Punishment(
        long id,
        PunishmentType type,
        UUID targetUuid,
        String targetName,
        UUID actorUuid,
        String actorName,
        Integer reasonId,
        String reason,
        long durationMillis,
        long createdAt,
        Long expiresAt,
        boolean active,
        String removedBy,
        Long removedAt,
        String removedReason,
        String shortenedBy,
        Long shortenedAt,
        String discordThreadId
) {
    public boolean isPermanent() {
        return durationMillis == DurationUtil.PERMANENT || expiresAt == null || expiresAt == DurationUtil.PERMANENT;
    }

    public boolean isExpired(long nowMillis) {
        return !isPermanent() && expiresAt <= nowMillis;
    }

    public boolean isCurrentlyActive(long nowMillis) {
        return active && !isExpired(nowMillis);
    }

    public Punishment withId(long newId) {
        return new Punishment(
                newId, type, targetUuid, targetName, actorUuid, actorName,
                reasonId, reason, durationMillis, createdAt, expiresAt, active,
                removedBy, removedAt, removedReason, shortenedBy, shortenedAt, discordThreadId
        );
    }

    public Punishment withDiscordThreadId(String threadId) {
        return new Punishment(
                id, type, targetUuid, targetName, actorUuid, actorName,
                reasonId, reason, durationMillis, createdAt, expiresAt, active,
                removedBy, removedAt, removedReason, shortenedBy, shortenedAt, threadId
        );
    }

    public Punishment withShortened(String newReason, long newDurationMillis, Long newExpiresAt, String actor, long timestamp) {
        return new Punishment(
                id, type, targetUuid, targetName, actorUuid, actorName,
                reasonId, newReason, newDurationMillis, createdAt, newExpiresAt, active,
                removedBy, removedAt, removedReason, actor, timestamp, discordThreadId
        );
    }

    public Punishment withRemoved(String actor, long timestamp, String removeReason) {
        return new Punishment(
                id, type, targetUuid, targetName, actorUuid, actorName,
                reasonId, reason, durationMillis, createdAt, expiresAt, false,
                actor, timestamp, removeReason, shortenedBy, shortenedAt, discordThreadId
        );
    }
}

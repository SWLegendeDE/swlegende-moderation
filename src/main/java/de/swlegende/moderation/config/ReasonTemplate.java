package de.swlegende.moderation.config;

import de.swlegende.moderation.util.DurationUtil;

public record ReasonTemplate(int id, String name, long durationMillis) {

    public boolean isPermanent() {
        return durationMillis == DurationUtil.PERMANENT;
    }

    public String formattedDuration() {
        return DurationUtil.formatDuration(durationMillis);
    }
}

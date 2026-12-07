package de.swlegende.moderation;

import de.swlegende.moderation.util.DurationUtil;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class DurationUtilTest {

    @Test
    void parsesAndFormatsScreenshotDurationsExactly() {
        assertEquals(DurationUtil.PERMANENT, DurationUtil.parseDuration("perm"));
        assertEquals("∞", DurationUtil.formatDuration(DurationUtil.PERMANENT));

        assertEquals("12h 0m 0s", DurationUtil.formatDuration(DurationUtil.parseDuration("12h")));
        assertEquals("3d 0h 0m", DurationUtil.formatDuration(DurationUtil.parseDuration("3d")));
        assertEquals("5d 0h 0m", DurationUtil.formatDuration(DurationUtil.parseDuration("5d")));
        assertEquals("7d 0h 0m", DurationUtil.formatDuration(DurationUtil.parseDuration("7d")));
        assertEquals("14d 0h 0m", DurationUtil.formatDuration(DurationUtil.parseDuration("14d")));
        assertEquals("1M 0d 0h", DurationUtil.formatDuration(DurationUtil.parseDuration("1M")));
    }

    @Test
    void parsesCompoundDurations() {
        long ms = DurationUtil.parseDuration("1M5d2h");
        assertEquals("1M 5d 2h", DurationUtil.formatDuration(ms));

        long mins = DurationUtil.parseDuration("30m");
        assertEquals("0h 30m 0s", DurationUtil.formatDuration(mins));
    }

    @Test
    void rejectsInvalidDurations() {
        assertThrows(IllegalArgumentException.class, () -> DurationUtil.parseDuration(""));
        assertThrows(IllegalArgumentException.class, () -> DurationUtil.parseDuration("abc"));
        assertThrows(IllegalArgumentException.class, () -> DurationUtil.parseDuration("0d"));
        assertThrows(IllegalArgumentException.class, () -> DurationUtil.parseDuration("-5d"));
    }

    @Test
    void formatsRemainingAndTimestamps() {
        long now = 1_700_000_000_000L;
        assertEquals("Permanent", DurationUtil.formatRemaining(null, now));
        assertEquals("Abgelaufen", DurationUtil.formatRemaining(now - 1000L, now));
        assertEquals("7d 0h 0m", DurationUtil.formatRemaining(now + 7 * DurationUtil.DAY_MS, now));
        assertEquals("Permanent", DurationUtil.formatTimestamp(null, ZoneId.of("Europe/Berlin")));
    }
}

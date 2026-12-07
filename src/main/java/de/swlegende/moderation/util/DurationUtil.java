package de.swlegende.moderation.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser und Formatter für Strafzeiten.
 * Format entspricht exakt den Vorgaben:
 *   Permanent: ∞
 *   >= 1 Monat (30d): 1M 0d 0h
 *   >= 1 Tag:         7d 0h 0m
 *   < 1 Tag:          12h 0m 0s
 */
public final class DurationUtil {

    public static final long PERMANENT = -1L;

    public static final long SECOND_MS = 1_000L;
    public static final long MINUTE_MS = 60L * SECOND_MS;
    public static final long HOUR_MS = 60L * MINUTE_MS;
    public static final long DAY_MS = 24L * HOUR_MS;
    public static final long WEEK_MS = 7L * DAY_MS;
    public static final long MONTH_MS = 30L * DAY_MS;
    public static final long YEAR_MS = 365L * DAY_MS;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("(\\d+)([yMwWdDhHmMsS])");
    private static final DateTimeFormatter DISCORD_DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy - HH:mm");

    private DurationUtil() {
    }

    /**
     * Parst Zeitangaben wie "perm", "permanent", "∞", "12h", "7d", "1M", "1M15d", "30m".
     * Großes 'M' steht für Monate (30 Tage), kleines 'm' für Minuten.
     *
     * @return Dauer in Millisekunden oder {@link #PERMANENT} (-1L) für permanent.
     * @throws IllegalArgumentException wenn der Eingabestring ungültig oder <= 0 ist.
     */
    public static long parseDuration(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Dauer darf nicht leer sein.");
        }
        String input = rawInput.trim();
        String lower = input.toLowerCase(Locale.ROOT);
        if (lower.equals("perm") || lower.equals("permanent") || lower.equals("forever")
                || lower.equals("inf") || lower.equals("infinite") || input.equals("∞") || input.equals("-1")) {
            return PERMANENT;
        }

        Matcher matcher = TOKEN_PATTERN.matcher(input);
        long totalMs = 0L;
        int matchedLength = 0;

        while (matcher.find()) {
            if (matcher.start() != matchedLength) {
                throw new IllegalArgumentException("Ungültiges Zeitformat: " + rawInput);
            }
            matchedLength = matcher.end();
            long value = Long.parseLong(matcher.group(1));
            String unit = matcher.group(2);
            switch (unit) {
                case "y", "Y" -> totalMs += Math.multiplyExact(value, YEAR_MS);
                case "M" -> totalMs += Math.multiplyExact(value, MONTH_MS);
                case "w", "W" -> totalMs += Math.multiplyExact(value, WEEK_MS);
                case "d", "D" -> totalMs += Math.multiplyExact(value, DAY_MS);
                case "h", "H" -> totalMs += Math.multiplyExact(value, HOUR_MS);
                case "m" -> totalMs += Math.multiplyExact(value, MINUTE_MS);
                case "s", "S" -> totalMs += Math.multiplyExact(value, SECOND_MS);
                default -> throw new IllegalArgumentException("Unbekannte Zeiteinheit: " + unit);
            }
        }

        if (matchedLength != input.length() || totalMs <= 0L) {
            throw new IllegalArgumentException("Ungültiges Zeitformat: " + rawInput);
        }

        return totalMs;
    }

    /**
     * Formatiert eine Dauer in Millisekunden im kompakten 3-Einheiten-Format:
     *   -1       -> "∞"
     *   >= 30d   -> "1M 0d 0h"
     *   >= 1d    -> "7d 0h 0m"
     *   < 1d     -> "12h 0m 0s"
     */
    public static String formatDuration(long durationMillis) {
        if (durationMillis == PERMANENT) {
            return "∞";
        }
        if (durationMillis <= 0L) {
            return "0h 0m 0s";
        }

        if (durationMillis >= MONTH_MS) {
            long months = durationMillis / MONTH_MS;
            long remAfterMonths = durationMillis % MONTH_MS;
            long days = remAfterMonths / DAY_MS;
            long remAfterDays = remAfterMonths % DAY_MS;
            long hours = remAfterDays / HOUR_MS;
            return months + "M " + days + "d " + hours + "h";
        }

        if (durationMillis >= DAY_MS) {
            long days = durationMillis / DAY_MS;
            long remAfterDays = durationMillis % DAY_MS;
            long hours = remAfterDays / HOUR_MS;
            long remAfterHours = remAfterDays % HOUR_MS;
            long minutes = remAfterHours / MINUTE_MS;
            return days + "d " + hours + "h " + minutes + "m";
        }

        long hours = durationMillis / HOUR_MS;
        long remAfterHours = durationMillis % HOUR_MS;
        long minutes = remAfterHours / MINUTE_MS;
        long remAfterMinutes = remAfterHours % MINUTE_MS;
        long seconds = remAfterMinutes / SECOND_MS;
        return hours + "h " + minutes + "m " + seconds + "s";
    }

    /**
     * Formatiert die verbleibende Zeit für Ban-Screen und Mute-Nachricht.
     */
    public static String formatRemaining(Long expiresAtMillis, long nowMillis) {
        if (expiresAtMillis == null || expiresAtMillis == PERMANENT) {
            return "Permanent";
        }
        long remaining = expiresAtMillis - nowMillis;
        if (remaining <= 0L) {
            return "Abgelaufen";
        }
        // Auf volle Sekunden aufrunden, damit "12h 0m 0s" direkt nach dem Mute nicht "11h 59m 59s" springt, wenn nur wenige ms vergangen sind
        if (remaining < MONTH_MS && remaining >= MINUTE_MS && (remaining % SECOND_MS) > 0) {
            remaining += (SECOND_MS - (remaining % SECOND_MS));
        }
        return formatDuration(remaining);
    }

    /**
     * Formatiert einen Unix-Zeitstempel (ms) als "dd.MM.yyyy - HH:mm" in der konfigurierten Zeitzone.
     */
    public static String formatTimestamp(Long epochMillis, ZoneId zoneId) {
        if (epochMillis == null || epochMillis == PERMANENT) {
            return "Permanent";
        }
        return Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(DISCORD_DATE_FORMAT);
    }
}

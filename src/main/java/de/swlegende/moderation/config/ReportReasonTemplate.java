package de.swlegende.moderation.config;

/**
 * Konfigurierbarer Report-Grund inkl. GUI-Item (Material, Slot, Farbe & Beschreibung).
 */
public record ReportReasonTemplate(
        int id,
        String key,
        String displayName,
        String material,
        int slot,
        String color,
        String description
) {
}

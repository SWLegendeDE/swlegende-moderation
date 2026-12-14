package de.swlegende.report;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.event.GlobalEventHandler;
import net.minestom.server.event.inventory.InventoryCloseEvent;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Öffnet ein echtes 27-Slot Chest-Inventar-GUI für /report <Spieler> auf Minestom-Servern
 * über den Plugin-Messaging-Channel "swlegende:moderation".
 *
 * Protokoll:
 *  - Velocity -> Backend: REPORT:OPEN|<targetUuid>|<targetName>|<guiTitle>|<id~key~name~material~slot~color~desc;;...>
 *  - Backend -> Velocity: REPORT:ACK|<targetUuid>
 *  - Backend -> Velocity: REPORT:SUBMIT|<targetUuid>|<targetName>|<reasonKey>
 */
public final class ReportGuiManager {

    private static final String CHANNEL = "swlegende:moderation";
    private static final int CANCEL_SLOT = 22;
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private static final Map<UUID, ReportGuiSession> ACTIVE_SESSIONS = new ConcurrentHashMap<>();

    private record ReportGuiSession(
            Inventory inventory,
            String targetUuid,
            String targetName,
            Map<Integer, String> slotToReasonKey
    ) {
    }

    private ReportGuiManager() {
    }

    public static void register() {
        GlobalEventHandler events = MinecraftServer.getGlobalEventHandler();

        events.addListener(PlayerPluginMessageEvent.class, event -> {
            String id = event.getIdentifier();
            if (id == null || !id.equalsIgnoreCase(CHANNEL)) {
                return;
            }
            String payload = event.getMessageString();
            if (payload == null || !payload.startsWith("REPORT:OPEN|")) {
                return;
            }
            handleOpenRequest(event.getPlayer(), payload);
        });

        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            ReportGuiSession session = ACTIVE_SESSIONS.get(player.getUniqueId());
            if (session == null || event.getInventory() != session.inventory()) {
                return;
            }
            event.setCancelled(true);

            int slot = event.getSlot();
            if (slot == CANCEL_SLOT) {
                ACTIVE_SESSIONS.remove(player.getUniqueId());
                player.closeInventory();
                return;
            }

            String reasonKey = session.slotToReasonKey().get(slot);
            if (reasonKey != null) {
                ACTIVE_SESSIONS.remove(player.getUniqueId());
                player.closeInventory();
                String submitPayload = "REPORT:SUBMIT|" + session.targetUuid() + "|" + session.targetName() + "|" + reasonKey;
                player.sendPluginMessage(CHANNEL, submitPayload.getBytes(StandardCharsets.UTF_8));
            }
        });

        events.addListener(InventoryCloseEvent.class, event -> {
            Player player = event.getPlayer();
            ReportGuiSession session = ACTIVE_SESSIONS.get(player.getUniqueId());
            if (session != null && event.getInventory() == session.inventory()) {
                ACTIVE_SESSIONS.remove(player.getUniqueId());
            }
        });

        events.addListener(PlayerDisconnectEvent.class, event ->
                ACTIVE_SESSIONS.remove(event.getPlayer().getUniqueId())
        );

        System.out.println("[SWLegende ReportGUI] Minestom Report-GUI-Handler erfolgreich aktiviert!");
    }

    private static void handleOpenRequest(Player player, String payload) {
        // Format: REPORT:OPEN|<targetUuid>|<targetName>|<guiTitle>|<reasonsEncoded>
        String[] parts = payload.split("\\|", 5);
        if (parts.length < 5) {
            return;
        }
        String targetUuid = parts[1].trim();
        String targetName = parts[2].trim();
        String rawTitle = parts[3].trim();
        String reasonsEncoded = parts[4].trim();

        // Sofort an Velocity bestätigen, dass das echte GUI geöffnet wird
        player.sendPluginMessage(CHANNEL, ("REPORT:ACK|" + targetUuid).getBytes(StandardCharsets.UTF_8));

        Component title = parseNoItalic(rawTitle.isEmpty()
                ? "<gradient:#FF2020:#2B0505><bold>Report</bold></gradient> <dark_gray>» <red>" + escapeMiniMessage(targetName)
                : rawTitle);

        Inventory inv = new Inventory(InventoryType.CHEST_3_ROW, title);

        // Dekorativer dunkler Rahmen (kein weißer Text)
        ItemStack filler = ItemStack.of(Material.GRAY_STAINED_GLASS_PANE)
                .withCustomName(Component.empty());
        for (int i = 0; i < 27; i++) {
            inv.setItemStack(i, filler);
        }

        Map<Integer, String> slotToReason = new HashMap<>();
        String[] entries = reasonsEncoded.split(";;");
        int fallbackSlot = 10;

        for (String entry : entries) {
            if (entry.isBlank()) {
                continue;
            }
            // id~key~displayName~material~slot~color~description
            String[] f = entry.split("~", 7);
            if (f.length < 5) {
                continue;
            }
            String key = f[1].trim();
            String displayName = f[2].trim();
            String matName = f[3].trim();
            int slot = parseInt(f[4].trim(), fallbackSlot++);
            String color = f.length >= 6 && !f[5].trim().isEmpty() ? f[5].trim() : "#FF5555";
            String desc = f.length >= 7 ? f[6].trim() : "";

            if (slot < 0 || slot >= 27 || slot == CANCEL_SLOT) {
                slot = findFreeSlot(slotToReason);
            }
            if (slot < 0) {
                continue;
            }

            Material mat = resolveMaterial(matName);
            String safeColor = (color.equalsIgnoreCase("white") || color.equalsIgnoreCase("#ffffff")) ? "#FF5555" : color;

            List<Component> lore = new ArrayList<>();
            lore.add(parseNoItalic("<dark_gray>Kategorie: <yellow>" + escapeMiniMessage(key)));
            if (!desc.isEmpty()) {
                lore.add(Component.empty());
                for (String wrappedLine : wrapText(desc, 34)) {
                    lore.add(parseNoItalic("<gray>" + escapeMiniMessage(wrappedLine)));
                }
            }
            lore.add(Component.empty());
            lore.add(parseNoItalic("<dark_gray>» <green>Klicke, um <red>" + escapeMiniMessage(targetName) + " <green>zu melden"));

            ItemStack item = ItemStack.of(mat)
                    .withCustomName(parseNoItalic("<" + safeColor + "><bold>" + escapeMiniMessage(displayName) + "</bold>"))
                    .withLore(lore);

            inv.setItemStack(slot, item);
            slotToReason.put(slot, key);
        }

        // Abbrechen-Button unten mittig (Slot 22)
        ItemStack cancelItem = ItemStack.of(Material.RED_STAINED_GLASS_PANE)
                .withCustomName(parseNoItalic("<red><bold>Abbrechen</bold>"))
                .withLore(List.of(parseNoItalic("<gray>Klicke, um das Report-Menü zu schließen")));
        inv.setItemStack(CANCEL_SLOT, cancelItem);

        ACTIVE_SESSIONS.put(player.getUniqueId(), new ReportGuiSession(inv, targetUuid, targetName, slotToReason));
        player.openInventory(inv);
    }

    private static Material resolveMaterial(String raw) {
        if (raw == null || raw.isBlank()) {
            return Material.PAPER;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (!key.contains(":")) {
            key = "minecraft:" + key;
        }
        Material mat = Material.fromKey(key);
        return mat != null ? mat : Material.PAPER;
    }

    private static int findFreeSlot(Map<Integer, String> used) {
        for (int s = 10; s <= 16; s++) {
            if (!used.containsKey(s)) {
                return s;
            }
        }
        for (int s = 0; s < 27; s++) {
            if (s != CANCEL_SLOT && !used.containsKey(s)) {
                return s;
            }
        }
        return -1;
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static Component parseNoItalic(String miniMessage) {
        return MM.deserialize(miniMessage).decoration(TextDecoration.ITALIC, false);
    }

    private static List<String> wrapText(String text, int maxChars) {
        List<String> lines = new ArrayList<>();
        String[] words = text.split("\\s+");
        StringBuilder current = new StringBuilder();
        for (String w : words) {
            if (current.length() + w.length() + 1 > maxChars && !current.isEmpty()) {
                lines.add(current.toString());
                current.setLength(0);
            }
            if (!current.isEmpty()) {
                current.append(' ');
            }
            current.append(w);
        }
        if (!current.isEmpty()) {
            lines.add(current.toString());
        }
        return lines;
    }

    private static String escapeMiniMessage(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("<", "\\<");
    }
}

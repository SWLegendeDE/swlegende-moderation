package de.swlegende.report;

import net.minestom.server.MinecraftServer;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bootstrap-Wrapper für swlegende-server.jar, der das Minestom Report-GUI-Modul
 * automatisch beim Serverstart am GlobalEventHandler registriert, ohne bestehenden
 * Code in de.swlegende.SwLegendeServer zu verändern.
 */
public final class ReportBootstrap {

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private ReportBootstrap() {
    }

    public static void main(String[] args) throws Exception {
        // Hintergrund-Thread registriert den Handler sobald MinecraftServer.init() abgeschlossen ist
        Thread hookThread = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 15_000L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    if (MinecraftServer.getGlobalEventHandler() != null) {
                        registerOnce();
                        return;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "SWLegende-ReportGUI-Hook");
        hookThread.setDaemon(true);
        hookThread.start();

        // Startet den originalen SWLegende Minestom Server unverändert
        de.swlegende.SwLegendeServer.main(args);

        // Falls main() direkt zurückkehrt, sofort registrieren
        registerOnce();
    }

    private static void registerOnce() {
        if (REGISTERED.compareAndSet(false, true)) {
            ReportGuiManager.register();
            NickTablistFix.register();
            try {
                Class<?> friendGui = Class.forName("de.swlegende.friends.FriendGuiManager");
                friendGui.getMethod("register").invoke(null);
            } catch (ClassNotFoundException ignored) {
            } catch (Throwable ex) {
                System.err.println("[SWLegende FriendsGUI] Fehler beim Starten: " + ex.getMessage());
            }
        }
    }
}

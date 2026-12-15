package de.swlegende.moderation;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import de.swlegende.moderation.command.*;
import de.swlegende.moderation.config.ConfigManager;
import de.swlegende.moderation.database.DatabaseManager;
import de.swlegende.moderation.database.PunishmentRepository;
import de.swlegende.moderation.discord.DiscordBotService;
import de.swlegende.moderation.listener.LuckPermsRankLogListener;
import de.swlegende.moderation.listener.ModerationListener;
import de.swlegende.moderation.service.MessageService;
import de.swlegende.moderation.service.ModerationService;
import de.swlegende.moderation.service.NickService;
import de.swlegende.moderation.service.NotifyService;
import de.swlegende.moderation.service.PermissionsExportService;
import de.swlegende.moderation.service.PlayerResolver;
import de.swlegende.moderation.service.PlayerStatsService;
import de.swlegende.moderation.service.ReportService;
import de.swlegende.moderation.service.WebActionPoller;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Hauptklasse des SWLegende Moderation Velocity-Plugins.
 */
@Plugin(
        id = "swlegende-moderation",
        name = "SWLegende Moderation",
        version = "1.0.0",
        description = "Professionelles Bann-, Mute- und Moderationssystem mit integriertem Discord-Bot für SWLegende.de",
        url = "https://www.swlegende.de",
        authors = {"SWLegende.de"},
        dependencies = {@Dependency(id = "luckperms", optional = true)}
)
public class ModerationPlugin {

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    private ExecutorService executor;
    private ConfigManager configManager;
    private DatabaseManager databaseManager;
    private PunishmentRepository repository;
    private MessageService messageService;
    private NotifyService notifyService;
    private PlayerResolver playerResolver;
    private DiscordBotService discordBotService;
    private ModerationService moderationService;
    private PlayerStatsService playerStatsService;
    private NickService nickService;
    private ReportService reportService;
    private PermissionsExportService permissionsExportService;
    private LuckPermsRankLogListener rankLogListener;
    private WebActionPoller webActionPoller;

    @Inject
    public ModerationPlugin(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        logger.info("Starte SWLegende Moderation Plugin v1.0.0 ...");

        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "SWLegende-Moderation-Worker");
            t.setDaemon(true);
            return t;
        });

        try {
            this.configManager = new ConfigManager(dataDirectory, logger);
            this.configManager.load();

            this.databaseManager = new DatabaseManager(configManager, logger);
            this.databaseManager.initialize();

            this.repository = new PunishmentRepository(databaseManager);
            this.messageService = new MessageService(configManager);
            this.notifyService = new NotifyService(server, configManager, repository, messageService, executor, logger);
            this.playerResolver = new PlayerResolver(server, repository, logger);
            this.discordBotService = new DiscordBotService(configManager, repository, executor, logger);
            this.moderationService = new ModerationService(
                    server, repository, playerResolver, messageService, notifyService, discordBotService, executor, logger
            );
            this.playerStatsService = new PlayerStatsService(
                    server, repository, playerResolver, messageService, executor, logger
            );
            this.nickService = new NickService(server, configManager, messageService, executor, logger);
            this.reportService = new ReportService(
                    server, configManager, repository, playerResolver, messageService, notifyService, discordBotService, executor, logger
            );
            this.permissionsExportService = new PermissionsExportService(server, dataDirectory, logger);

            // Plugin-Messaging-Channel für Backend-Mute-Sync registrieren (MC 1.19.1+ Signed Chat)
            server.getChannelRegistrar().register(ModerationService.MUTE_SYNC_CHANNEL);

            // Event-Listener registrieren
            server.getEventManager().register(this, new ModerationListener(
                    server, configManager, repository, moderationService, messageService, notifyService, playerStatsService, nickService, reportService, executor, logger
            ));

            // LuckPerms Rang-Log-Listener registrieren
            this.rankLogListener = new LuckPermsRankLogListener(server, configManager, discordBotService, logger);
            this.rankLogListener.register();
            new de.swlegende.moderation.service.GlobalTablistService(this, server).register();

            // Web-Dashboard Aktions-Sync starten
            this.webActionPoller = new WebActionPoller(
                    server, repository, moderationService, messageService, notifyService, reportService, discordBotService, logger
            );
            this.webActionPoller.start();

            // Bananen- & Playtime-Sync starten
            this.playerStatsService.start();

            // Commands registrieren
            registerCommands();

            // Aktive Namen für Tab-Completion, Permissions-Datei & Discord-Bot asynchron starten
            moderationService.refreshActiveNameCachesAsync();
            executor.execute(() -> permissionsExportService.exportNow());
            executor.execute(() -> discordBotService.start());

            logger.info("SWLegende Moderation Plugin erfolgreich aktiviert!");
        } catch (Exception ex) {
            logger.error("Kritischer Fehler beim Starten von SWLegende Moderation!", ex);
        }
    }

    private void registerCommands() {
        CommandManager cm = server.getCommandManager();

        cm.register(
                cm.metaBuilder("ban").aliases("b").plugin(this).build(),
                new BanCommand(server, configManager, moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("mute").aliases("m").plugin(this).build(),
                new MuteCommand(server, configManager, moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("unban").aliases("pardon").plugin(this).build(),
                new UnbanCommand(moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("unmute").plugin(this).build(),
                new UnmuteCommand(moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("kick").plugin(this).build(),
                new KickCommand(server, moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("build").plugin(this).build(),
                new BuildCommand(server, moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("chatlog").aliases("cl").plugin(this).build(),
                new ChatlogCommand(server, moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("bananen").aliases("bananas", "coins", "bal", "balance").plugin(this).build(),
                new BananenCommand(server, playerStatsService, messageService)
        );
        cm.register(
                cm.metaBuilder("scoreboard").aliases("sb", "swscoreboard").plugin(this).build(),
                new ScoreboardCommand(server, playerStatsService, messageService)
        );
        cm.register(
                cm.metaBuilder("nick").plugin(this).build(),
                new NickCommand(nickService, messageService)
        );
        cm.register(
                cm.metaBuilder("unnick").aliases("unick").plugin(this).build(),
                new UnnickCommand(nickService, messageService)
        );
        cm.register(
                cm.metaBuilder("realname").aliases("rn", "nickinfo").plugin(this).build(),
                new RealnameCommand(nickService, messageService)
        );
        cm.register(
                cm.metaBuilder("playtime").aliases("spielzeit", "pt").plugin(this).build(),
                new PlaytimeCommand(server, playerStatsService)
        );
        cm.register(
                cm.metaBuilder("rang").aliases("rank").plugin(this).build(),
                new RangCommand(server, playerStatsService)
        );
        cm.register(
                cm.metaBuilder("discord").aliases("dc").plugin(this).build(),
                new DiscordCommand(messageService)
        );
        cm.register(
                cm.metaBuilder("ping").plugin(this).build(),
                new PingCommand(server, messageService)
        );
        cm.register(
                cm.metaBuilder("namemc").aliases("nmc").plugin(this).build(),
                new NameMcCommand(messageService)
        );
        cm.register(
                cm.metaBuilder("verify").aliases("link", "ea").plugin(this).build(),
                new VerifyCommand(configManager, repository, messageService, executor, logger)
        );
        cm.register(
                cm.metaBuilder("shorten").aliases("shortenban", "shortenmute", "verkuerzen").plugin(this).build(),
                new ShortenCommand(moderationService, messageService)
        );
        cm.register(
                cm.metaBuilder("notify").aliases("modnotify").plugin(this).build(),
                new NotifyCommand(notifyService, messageService)
        );
        cm.register(
                cm.metaBuilder("check").aliases("baninfo", "punishinfo", "history").plugin(this).build(),
                new CheckCommand(server, configManager, repository, playerResolver, messageService, executor, logger)
        );
        cm.register(
                cm.metaBuilder("report").plugin(this).build(),
                new ReportCommand(server, configManager, reportService)
        );
        cm.register(
                cm.metaBuilder("reports").aliases("reportlist").plugin(this).build(),
                new ReportsCommand(reportService, messageService)
        );
        cm.register(
                cm.metaBuilder("moderation").aliases("swmod").plugin(this).build(),
                new ModerationAdminCommand(this, configManager, databaseManager, discordBotService, messageService)
        );
    }

    public void reloadAsync(CommandSource requester) {
        executor.execute(() -> {
            try {
                configManager.load();
                discordBotService.reload();
                moderationService.refreshActiveNameCachesAsync();
                if (nickService != null) {
                    server.getAllPlayers().forEach(nickService::syncNickStateToBackend);
                }
                if (permissionsExportService != null) {
                    permissionsExportService.exportNow();
                }
                requester.sendMessage(messageService.success(
                        "Konfiguration erfolgreich neu geladen! (Discord-Bot: " + discordBotService.getStatusMessage() + ")"
                ));
            } catch (Exception ex) {
                logger.error("Fehler beim Neuladen der Konfiguration", ex);
                requester.sendMessage(messageService.error("Fehler beim Neuladen: " + ex.getMessage()));
            }
        });
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        logger.info("Fahre SWLegende Moderation Plugin herunter...");
        if (reportService != null) {
            reportService.stop();
        }
        if (playerStatsService != null) {
            playerStatsService.stop();
        }
        if (webActionPoller != null) {
            webActionPoller.stop();
        }
        if (rankLogListener != null) {
            rankLogListener.unregister();
        }
        if (discordBotService != null) {
            discordBotService.shutdown();
        }
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
        logger.info("SWLegende Moderation Plugin sauber beendet.");
    }
}

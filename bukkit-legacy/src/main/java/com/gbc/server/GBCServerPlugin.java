package com.gbc.server;

import com.gbc.server.command.CouponCommand;
import com.gbc.server.command.GbcCommand;
import com.gbc.server.config.BukkitConfigAdapter;
import com.gbc.server.config.ConfigStore;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.gui.ShopGuiManager;
import com.gbc.server.listener.PlayerEventListener;
import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import com.gbc.server.storage.GbcRepository;
import com.gbc.server.storage.StorageFactory;
import com.gbc.server.web.EmbeddedWebServer;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * GBCServerPlugin 主入口：Gbcserver-Go 轻量便携版（适合小型服务器）。
 * 默认仅启用白名单与内嵌 Web，其他扩展模块可在 config.yml 或 Web 管理端自行开启。
 */
public final class GBCServerPlugin extends JavaPlugin implements EmbeddedWebServer.ServerBridge {
    private SchedulerCompat scheduler;
    private GbcRepository repository;
    private GbcService gbcService;
    private ItemDeliveryService deliveryService;
    private PlayerEventListener playerListener;
    private ShopGuiManager shopGuiManager;
    private EmbeddedWebServer webServer;
    private final Object configLock = new Object();
    private volatile String cachedServerVersion = "";
    private volatile String cachedServerMotd = "";
    private volatile int cachedMaxPlayers = 0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        syncConfigWithDefaults();
        reloadConfig();

        this.scheduler = new SchedulerCompat(this);
        PluginSettings settings = PluginSettings.fromConfig(BukkitConfigAdapter.wrap(getConfig()));

        try {
            this.repository = StorageFactory.open(getDataFolder(), settings, getLogger());
        } catch (SQLException ex) {
            getLogger().log(Level.SEVERE, "初始化数据存储失败，插件将停用。", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        this.gbcService = new GbcService(repository, settings);
        this.deliveryService = new ItemDeliveryService(gbcService, scheduler, getLogger());
        this.playerListener = new PlayerEventListener(gbcService, deliveryService, scheduler, getLogger());
        this.shopGuiManager = new ShopGuiManager(gbcService, deliveryService, scheduler, getLogger());
        try {
            this.webServer = new EmbeddedWebServer(gbcService, this, getLogger());
        } catch (LinkageError ex) {
            this.webServer = null;
            getLogger().log(Level.WARNING, "当前 Java 运行时缺少 jdk.httpserver 模块，内嵌 Web 服务已自动降级禁用，游戏内指令与数据库功能仍可正常使用。", ex);
        }

        getServer().getPluginManager().registerEvents(playerListener, this);
        getServer().getPluginManager().registerEvents(shopGuiManager, this);

        refreshCachedServerMeta();
        playerListener.seedOnlinePlayers(Bukkit.getOnlinePlayers());

        PluginCommand gbcCmd = getCommand("gbc");
        if (gbcCmd != null) {
            GbcCommand executor = new GbcCommand(this, gbcService, shopGuiManager, scheduler);
            gbcCmd.setExecutor(executor);
            gbcCmd.setTabCompleter(executor);
        }
        PluginCommand couponCmd = getCommand("coupon");
        if (couponCmd != null) {
            couponCmd.setExecutor(new CouponCommand(gbcService, deliveryService, scheduler, getLogger()));
        }

        long flushTicks = settings.playtimeFlushIntervalSeconds * 20L;
        scheduler.runSyncTimer(new Runnable() {
            @Override
            public void run() {
                refreshCachedServerMeta();
                playerListener.flushAllOnlineAsync();
            }
        }, flushTicks, flushTicks);

        startOrRestartWeb();

        getLogger().info("GBCServerPlugin v" + getDescription().getVersion() + "（轻量便携版）已启用"
                + " [storage=" + repository.getBackendName()
                + ", Folia=" + scheduler.isFoliaServer()
                + ", whitelist=" + settings.whitelistMode
                + ", signin=" + settings.signInEnabled
                + ", shop=" + settings.shopEnabled
                + ", coupon=" + settings.couponEnabled
                + ", leaderboard=" + settings.leaderboardEnabled
                + ", web=" + settings.webEnabled + "]。");
    }

    @Override
    public void onDisable() {
        if (webServer != null) {
            webServer.stop();
        }
        if (playerListener != null) {
            playerListener.flushAllOnDisable();
        }
        if (repository != null) {
            try {
                repository.flush();
            } catch (SQLException ex) {
                getLogger().log(Level.WARNING, "停服刷盘存储失败", ex);
            }
            repository.close();
        }
        getLogger().info("GBCServerPlugin 已停用。");
    }

    private void syncConfigWithDefaults() {
        File configFile = new File(getDataFolder(), "config.yml");
        if (!configFile.isFile()) {
            return;
        }
        try {
            ConfigStore.YamlFileConfigStore rawDisk = new ConfigStore.YamlFileConfigStore();
            rawDisk.load(configFile.toPath());
            PluginSettings initialSettings = PluginSettings.fromConfig(rawDisk);
            Map<String, Object> syncOverrides = StorageFactory.buildConfigSyncOverrides(getDataFolder(), initialSettings);
            List<String> syncedKeys = rawDisk.syncMissingDefaults(configFile.toPath(), "/default-config.yml", syncOverrides);
            if (!syncedKeys.isEmpty()) {
                getLogger().info("检测到版本升级，已自动向 config.yml 补齐 " + syncedKeys.size()
                        + " 个新增配置项（旧配置已备份至 config.yml.bak）: " + String.join(", ", syncedKeys));
                if ("sqlite".equals(syncOverrides.get("database.type"))) {
                    getLogger().info("检测到已有 SQLite 数据库 (" + initialSettings.databaseFilename
                            + ")，已在 config.yml 中保留 database.type: sqlite 以保护旧数据。");
                }
            }
        } catch (IOException ex) {
            getLogger().log(Level.WARNING, "自动同步 config.yml 新增配置项失败，将继续使用现有配置。", ex);
        }
    }

    public GbcRepository getRepository() {
        return repository;
    }

    public StorageFactory.MigrationResult migrateDatabase(PluginSettings.DatabaseType targetType) throws SQLException {
        return StorageFactory.migrate(repository, targetType, getDataFolder(), gbcService.getSettings(), getLogger());
    }

    public void reloadPluginConfig() {
        synchronized (configLock) {
            reloadConfig();
            PluginSettings next = PluginSettings.fromConfig(BukkitConfigAdapter.wrap(getConfig()));
            gbcService.updateSettings(next);
            startOrRestartWeb();
        }
    }

    public void invalidatePlayerWebSessions(String username) {
        if (webServer != null) {
            webServer.invalidatePlayerSessions(username);
        }
    }

    public void flushPendingForPlayer(org.bukkit.entity.Player player) {
        if (deliveryService != null && player != null) {
            deliveryService.flushPendingForPlayer(player);
        }
    }

    public void invalidateAdminWebSessions() {
        if (webServer != null) {
            webServer.invalidateAllAdminSessions();
        }
    }

    private void refreshCachedServerMeta() {
        this.cachedServerVersion = Bukkit.getVersion();
        this.cachedServerMotd = Bukkit.getMotd();
        this.cachedMaxPlayers = Bukkit.getMaxPlayers();
    }

    private void startOrRestartWeb() {
        if (webServer == null) {
            return;
        }
        PluginSettings s = gbcService.getSettings();
        if (!s.webEnabled) {
            webServer.stop();
            return;
        }
        if (webServer.isListeningOn(s.webBindHost, s.webPort)) {
            return;
        }
        try {
            webServer.start();
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "启动内嵌 Web 服务失败（请检查端口 " + s.webPort + " 是否被占用）", ex);
        } catch (LinkageError ex) {
            this.webServer = null;
            getLogger().log(Level.WARNING, "当前 Java 运行时缺少 jdk.httpserver 模块，内嵌 Web 服务已自动降级禁用，游戏内指令与数据库功能仍可正常使用。", ex);
        }
    }

    // ==================== ServerBridge 实现（供内嵌 Web 实时调用） ====================

    @Override
    public Models.ServerSnapshot captureServerSnapshot() {
        PluginSettings s = gbcService.getSettings();
        List<String> names = playerListener != null
                ? playerListener.getOnlinePlayerNamesSnapshot()
                : new ArrayList<String>();
        return new Models.ServerSnapshot(
                s.serverName,
                cachedServerVersion,
                cachedServerMotd,
                names.size(),
                cachedMaxPlayers,
                names,
                s.whitelistMode.name().toLowerCase(),
                s.shopEnabled,
                s.signInEnabled,
                s.couponEnabled,
                s.leaderboardEnabled,
                s.webAllowRegistration,
                "/admin".equals(s.webAdminPath)
        );
    }

    @Override
    public List<String> listServerMaterials() {
        return ItemDeliveryService.listServerItemIds();
    }

    @Override
    public boolean isValidMaterial(String itemId) {
        return ItemDeliveryService.resolveMaterial(itemId) != null;
    }

    @Override
    public void triggerDeliveryIfOnline(final String playerName) {
        scheduler.runSync(new Runnable() {
            @Override
            public void run() {
                deliveryService.flushPendingForPlayerName(playerName);
            }
        });
    }

    @Override
    public PluginSettings updateConfigFromWeb(JSONObject patch) {
        synchronized (configLock) {
            PluginSettings next = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(getConfig()), patch);
            saveConfig();
            gbcService.updateSettings(next);
            return next;
        }
    }
}

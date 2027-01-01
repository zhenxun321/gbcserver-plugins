package com.gbc.server.platform;

import com.gbc.server.config.ConfigStore;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.service.GbcService;
import com.gbc.server.storage.GbcRepository;
import com.gbc.server.storage.StorageFactory;
import com.gbc.server.web.EmbeddedWebServer;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * GBCServerPlugin 跨平台运行时引擎（供 SpongeAPI 7 / 8 / 14 与 Fabric / Forge / NeoForge 共享，
 * 复用 core 的默认 JSON / 可选外置 SQLite 存储与内嵌 Web 服务）。
 */
public final class PortableRuntime implements EmbeddedWebServer.ServerBridge {
    private static final class SessionEntry {
        final String playerName;
        volatile long lastFlushAt;

        SessionEntry(String playerName, long lastFlushAt) {
            this.playerName = playerName;
            this.lastFlushAt = lastFlushAt;
        }
    }

    private final PortablePlatform platform;
    private final Logger julLogger;
    private final Object configLock = new Object();
    private final Map<UUID, SessionEntry> activeSessions = new ConcurrentHashMap<>();
    private final Set<UUID> deliveringPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> couponInFlight = ConcurrentHashMap.newKeySet();

    private Path configFile;
    private ConfigStore.YamlFileConfigStore configStore;
    private GbcRepository repository;
    private GbcService gbcService;
    private EmbeddedWebServer webServer;

    private volatile String cachedServerVersion = "";
    private volatile String cachedServerMotd = "";
    private volatile int cachedMaxPlayers = 0;

    public PortableRuntime(PortablePlatform platform, Logger julLogger) {
        this.platform = platform;
        this.julLogger = julLogger;
    }

    public boolean start() {
        try {
            Path dataDir = platform.getDataDirectory();
            this.configFile = dataDir.resolve("config.yml");
            this.configStore = ConfigStore.YamlFileConfigStore.loadOrCreate(configFile, "/default-config.yml");
            PluginSettings initialSettings = PluginSettings.fromConfig(configStore);
            Map<String, Object> syncOverrides = StorageFactory.buildConfigSyncOverrides(dataDir.toFile(), initialSettings);
            List<String> syncedKeys = configStore.syncMissingDefaults(configFile, "/default-config.yml", syncOverrides);
            if (!syncedKeys.isEmpty()) {
                platform.logInfo("检测到版本升级，已自动向 config.yml 补齐 " + syncedKeys.size()
                        + " 个新增配置项（旧配置已备份至 config.yml.bak）: " + String.join(", ", syncedKeys));
                if ("sqlite".equals(syncOverrides.get("database.type"))) {
                    platform.logInfo("检测到已有 SQLite 数据库 (" + initialSettings.databaseFilename
                            + ")，已在 config.yml 中保留 database.type: sqlite 以保护旧数据。");
                }
            }
            PluginSettings settings = PluginSettings.fromConfig(configStore);

            this.repository = StorageFactory.open(dataDir.toFile(), settings, julLogger);
            this.gbcService = new GbcService(repository, settings);

            try {
                this.webServer = new EmbeddedWebServer(gbcService, this, julLogger);
            } catch (LinkageError ex) {
                this.webServer = null;
                platform.logWarning("当前 Java 运行时缺少 jdk.httpserver 模块，内嵌 Web 服务已自动降级禁用。", ex);
            }

            refreshCachedServerMeta();
            platform.scheduleSyncRepeating(new Runnable() {
                @Override
                public void run() {
                    refreshCachedServerMeta();
                    flushAllOnlineAsync();
                }
            }, settings.playtimeFlushIntervalSeconds, settings.playtimeFlushIntervalSeconds);

            startOrRestartWeb();

            platform.logInfo("GBCServerPlugin v" + platform.getPluginVersion() + "（便携版）已启用"
                    + " [storage=" + repository.getBackendName()
                    + ", whitelist=" + settings.whitelistMode
                    + ", signin=" + settings.signInEnabled
                    + ", shop=" + settings.shopEnabled
                    + ", coupon=" + settings.couponEnabled
                    + ", leaderboard=" + settings.leaderboardEnabled
                    + ", web=" + settings.webEnabled + "]。");
            return true;
        } catch (Throwable ex) {
            platform.logSevere("初始化 GBCServerPlugin 失败，插件将停用。", ex);
            stop();
            return false;
        }
    }

    public void stop() {
        platform.cancelScheduledTasks();
        if (webServer != null) {
            webServer.stop();
        }
        flushAllOnDisable();
        if (repository != null) {
            try {
                repository.flush();
            } catch (SQLException ex) {
                platform.logWarning("停服刷盘存储失败", ex);
            }
            repository.close();
        }
        platform.logInfo("GBCServerPlugin 已停用。");
    }

    public Models.WhitelistCheckResult checkPreLogin(String playerName) {
        if (gbcService == null) {
            return Models.WhitelistCheckResult.allow();
        }
        if (gbcService.getSettings().whitelistMode == PluginSettings.WhitelistMode.OFF) {
            return Models.WhitelistCheckResult.allow();
        }
        try {
            return gbcService.checkPreLogin(playerName);
        } catch (SQLException ex) {
            platform.logWarning("检查玩家白名单失败: " + playerName, ex);
            return Models.WhitelistCheckResult.deny("白名单校验异常，请稍后重试。");
        }
    }

    public void onPlayerJoin(final UUID playerId, final String playerName) {
        if (gbcService == null || playerId == null || playerName == null) {
            return;
        }
        activeSessions.put(playerId, new SessionEntry(playerName, System.currentTimeMillis()));
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    if (gbcService.getSettings().autoCreateUserOnJoin) {
                        gbcService.ensurePlayerExists(playerName, playerId);
                    }
                    flushPendingForPlayer(playerId, playerName);
                } catch (SQLException ex) {
                    platform.logWarning("初始化玩家数据失败: " + playerName, ex);
                }
            }
        });
    }

    public void onPlayerQuit(final UUID playerId) {
        if (gbcService == null || playerId == null) {
            return;
        }
        final SessionEntry entry = activeSessions.remove(playerId);
        if (entry == null) {
            return;
        }
        final long delta = Math.max(0L, System.currentTimeMillis() - entry.lastFlushAt);
        if (delta <= 0L) {
            return;
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    gbcService.addOnlineTime(entry.playerName, delta);
                } catch (SQLException ex) {
                    platform.logWarning("保存玩家在线时长失败: " + entry.playerName, ex);
                }
            }
        });
    }

    public void flushPendingForPlayer(final UUID playerId, final String playerName) {
        if (gbcService == null || playerId == null || !platform.isPlayerOnline(playerId)) {
            return;
        }
        if (!deliveringPlayers.add(playerId)) {
            return;
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.PendingDelivery> pending = gbcService.getPendingDeliveries(playerName);
                    if (pending.isEmpty()) {
                        deliveringPlayers.remove(playerId);
                        return;
                    }
                    final int maxAllowed = gbcService.getSettings().maxItemAmount;
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            boolean handedOff = false;
                            try {
                                if (!platform.isPlayerOnline(playerId)) {
                                    return;
                                }
                                final List<Long> completedIds = new ArrayList<>();
                                for (Models.PendingDelivery delivery : pending) {
                                    if (platform.deliverItemsSync(playerId, delivery, maxAllowed)) {
                                        completedIds.add(delivery.id);
                                    }
                                }
                                if (!completedIds.isEmpty()) {
                                    handedOff = true;
                                    platform.runAsync(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                for (Long id : completedIds) {
                                                    try {
                                                        gbcService.completePendingDelivery(id);
                                                    } catch (SQLException ex) {
                                                        platform.logWarning("核销已发货账本记录失败 id=" + id, ex);
                                                    }
                                                }
                                            } finally {
                                                deliveringPlayers.remove(playerId);
                                            }
                                        }
                                    });
                                }
                            } finally {
                                if (!handedOff) {
                                    deliveringPlayers.remove(playerId);
                                }
                            }
                        }
                    });
                } catch (Throwable ex) {
                    deliveringPlayers.remove(playerId);
                    platform.logWarning("读取玩家待发货列表失败: " + playerName, ex);
                }
            }
        });
    }

    public void handleCouponCommand(final PortablePlatform.CommandActor actor, String[] args) {
        if (gbcService == null) {
            actor.sendMessage("[GBC] 插件尚未就绪。");
            return;
        }
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        if (!actor.hasPermission("gbc.coupon")) {
            actor.sendMessage("[GBC] 你没有使用兑换码的权限。");
            return;
        }
        if (args.length != 1 || args[0].trim().isEmpty()) {
            actor.sendMessage("用法: /coupon <兑换码>");
            return;
        }
        final String code = args[0].trim();
        final UUID playerId = actor.getPlayerId();
        final String playerName = actor.getName();
        if (!couponInFlight.add(playerId)) {
            actor.sendMessage("[GBC] 正在处理上一次兑换，请稍候...");
            return;
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.RedeemResult result = gbcService.redeemCoupon(playerName, code);
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            couponInFlight.remove(playerId);
                            if (!platform.isPlayerOnline(playerId)) {
                                return;
                            }
                            platform.sendPlayerMessage(playerId, "[GBC] " + result.message);
                            if (result.success) {
                                flushPendingForPlayer(playerId, playerName);
                            }
                        }
                    });
                } catch (Throwable ex) {
                    couponInFlight.remove(playerId);
                    platform.logWarning("兑换码核销异常: " + playerName, ex);
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            if (platform.isPlayerOnline(playerId)) {
                                platform.sendPlayerMessage(playerId, "[GBC] 兑换服务异常，请稍后重试。");
                            }
                        }
                    });
                }
            }
        });
    }

    public void handleGbcCommand(final PortablePlatform.CommandActor actor, String[] args) {
        if (gbcService == null) {
            actor.sendMessage("[GBC] 插件尚未就绪。");
            return;
        }
        if (args.length == 0 || "help".equalsIgnoreCase(args[0])) {
            sendHelp(actor);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "sign":
                handleSign(actor);
                return;
            case "shop":
                handleShopList(actor);
                return;
            case "buy":
                handleShopBuy(actor, args);
                return;
            case "claim":
                handleClaim(actor);
                return;
            case "profile":
            case "info":
                handleProfile(actor);
                return;
            case "top":
            case "rank":
                handleTop(actor, args.length >= 2 ? args[1] : "points");
                return;
            case "passwd":
            case "password":
                handleSetPassword(actor, args);
                return;
            case "admin":
                handleAdmin(actor, args);
                return;
            default:
                sendHelp(actor);
        }
    }

    private void handleSign(final PortablePlatform.CommandActor actor) {
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        final String name = actor.getName();
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.SignInResult result = gbcService.signIn(name);
                    replySync(actor, result.success
                            ? "[GBC] " + result.message + " | 当前积分: " + result.totalPoints
                            : "[GBC] " + result.message);
                } catch (SQLException ex) {
                    platform.logWarning("签到失败", ex);
                    replySync(actor, "[GBC] 签到失败，请稍后重试。");
                }
            }
        });
    }

    private void handleShopList(final PortablePlatform.CommandActor actor) {
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        if (!gbcService.getSettings().shopEnabled) {
            actor.sendMessage("[GBC] 积分商城当前已关闭。");
            return;
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.ShopItem> items = gbcService.listShopItems();
                    final Models.UserProfile user = actor.isPlayer() ? gbcService.getUserByName(actor.getName()) : null;
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            actor.sendMessage("===== GBC 积分商城 =====");
                            if (user != null) {
                                actor.sendMessage("当前可用积分: " + user.points + " | 购买指令: /gbc buy <商品ID>");
                            }
                            if (items.isEmpty()) {
                                actor.sendMessage("商城暂无上架商品。");
                                return;
                            }
                            for (Models.ShopItem item : items) {
                                String stockText = item.stock == null ? "无限" : String.valueOf(item.stock);
                                actor.sendMessage("[" + item.id + "] " + item.name + " (" + item.itemId + " x" + item.amount
                                        + ") - " + item.points + " 积分 | 库存: " + stockText);
                            }
                        }
                    });
                } catch (SQLException ex) {
                    platform.logWarning("查询商城商品失败", ex);
                    replySync(actor, "[GBC] 加载商城失败，请稍后重试。");
                }
            }
        });
    }

    private void handleShopBuy(final PortablePlatform.CommandActor actor, String[] args) {
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        if (args.length != 2 || args[1].trim().isEmpty()) {
            actor.sendMessage("用法: /gbc buy <商品ID>（可通过 /gbc shop 查看商品ID）");
            return;
        }
        final String shopItemId = args[1].trim();
        final UUID playerId = actor.getPlayerId();
        final String playerName = actor.getName();
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.PurchaseResult result = gbcService.purchaseShopItem(playerName, shopItemId);
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            if (result.success) {
                                actor.sendMessage("[GBC] " + result.message + " 剩余积分: " + result.remainingPoints);
                                flushPendingForPlayer(playerId, playerName);
                            } else {
                                actor.sendMessage("[GBC] " + result.message);
                            }
                        }
                    });
                } catch (Throwable ex) {
                    platform.logWarning("购买商品异常: " + playerName, ex);
                    replySync(actor, "[GBC] 购买失败，请稍后重试。");
                }
            }
        });
    }

    private void handleClaim(final PortablePlatform.CommandActor actor) {
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        actor.sendMessage("[GBC] 正在检查并发放你的待领取物品...");
        flushPendingForPlayer(actor.getPlayerId(), actor.getName());
    }

    private void handleProfile(final PortablePlatform.CommandActor actor) {
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 请在游戏内查看个人资料。");
            return;
        }
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        final String name = actor.getName();
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.UserProfile user = gbcService.getUserByName(name);
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            actor.sendMessage("===== GBC 玩家资料 =====");
                            if (user == null) {
                                actor.sendMessage("玩家: " + name + " (未建档)");
                                actor.sendMessage("积分: 0 | 累计签到: 0 天 (连续 0 天)");
                                actor.sendMessage("在线时长: 0 小时 0 分钟");
                                actor.sendMessage("网页密码: 未设置（可用 /gbc passwd <密码> 设置）");
                                return;
                            }
                            actor.sendMessage("玩家: " + user.name + " (" + user.status + ")");
                            actor.sendMessage("积分: " + user.points + " | 累计签到: " + user.totalDays
                                    + " 天 (连续 " + user.consecutiveDays + " 天)");
                            actor.sendMessage("在线时长: " + formatDuration(user.onlineTimeMs));
                            actor.sendMessage("网页密码: " + (user.hasPassword ? "已设置" : "未设置（可用 /gbc passwd <密码> 设置）"));
                        }
                    });
                } catch (SQLException ex) {
                    platform.logWarning("查询玩家资料失败", ex);
                }
            }
        });
    }

    private void handleTop(final PortablePlatform.CommandActor actor, final String sortBy) {
        if (actor.isPlayer() && !actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        if (!gbcService.getSettings().leaderboardEnabled) {
            actor.sendMessage("[GBC] 排行榜功能当前未启用（可在 config.yml 或 Web 管理端开启）。");
            return;
        }
        final boolean byTime = "time".equalsIgnoreCase(sortBy) || "online".equalsIgnoreCase(sortBy);
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.LeaderboardEntry> entries = gbcService.getLeaderboard(byTime ? "time" : "points", 10);
                    platform.runSync(new Runnable() {
                        @Override
                        public void run() {
                            actor.sendMessage("===== GBC " + (byTime ? "在线时长" : "积分") + "排行榜 (Top 10) =====");
                            if (entries.isEmpty()) {
                                actor.sendMessage("暂无排行数据。");
                                return;
                            }
                            for (Models.LeaderboardEntry e : entries) {
                                String metric = byTime
                                        ? formatDuration(e.onlineTimeMs)
                                        : (e.points + " 积分 (签到 " + e.totalDays + " 天)");
                                actor.sendMessage("#" + e.rank + " " + e.name + " - " + metric);
                            }
                        }
                    });
                } catch (SQLException ex) {
                    platform.logWarning("查询排行榜失败", ex);
                }
            }
        });
    }

    private void handleSetPassword(final PortablePlatform.CommandActor actor, String[] args) {
        if (!actor.isPlayer()) {
            actor.sendMessage("[GBC] 请使用 /gbc admin webpass <用户名> <密码> 设置管理员网页账号。");
            return;
        }
        if (!actor.hasPermission("gbc.use")) {
            actor.sendMessage("[GBC] 权限不足。");
            return;
        }
        if (args.length != 2) {
            actor.sendMessage("用法: /gbc passwd <6-72位新密码>");
            return;
        }
        final String playerName = actor.getName();
        final String newPassword = args[1];
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.UserProfile existing = gbcService.getUserByName(playerName);
                    if (existing != null && existing.hasPassword && gbcService.getSettings().webEnabled) {
                        replySync(actor, "[GBC] 为避免明文密码写入服务端日志，已设置密码的账号请前往网页端修改密码。");
                        return;
                    }
                    gbcService.setPlayerPassword(playerName, newPassword);
                    if (webServer != null) {
                        webServer.invalidatePlayerSessions(playerName);
                    }
                    replySync(actor, "[GBC] 网页端登录密码已更新！");
                } catch (IllegalArgumentException ex) {
                    replySync(actor, "[GBC] " + ex.getMessage());
                } catch (SQLException ex) {
                    platform.logWarning("设置玩家密码失败", ex);
                }
            }
        });
    }

    private void handleAdmin(final PortablePlatform.CommandActor actor, final String[] args) {
        if (!actor.hasPermission("gbc.admin")) {
            actor.sendMessage("[GBC] 需要管理员权限 (gbc.admin)。");
            return;
        }
        if (args.length < 2) {
            sendAdminHelp(actor);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "reload":
                platform.runAsync(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            reloadPluginConfig();
                            replySync(actor, "[GBC] 配置已热重载（database.* 与 playtime.flush-interval-seconds 需重启服务器生效）。");
                        } catch (Throwable ex) {
                            platform.logWarning("重载配置失败", ex);
                            replySync(actor, "[GBC] 重载配置失败，请检查服务端日志。");
                        }
                    }
                });
                return;
            case "webpass":
                if (args.length != 4) {
                    actor.sendMessage("用法: /gbc admin webpass <管理员用户名> <至少8位密码>");
                    return;
                }
                final String adminUser = args[2];
                final String adminPass = args[3];
                platform.runAsync(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            gbcService.setAdminAccount(adminUser, adminPass);
                            if (webServer != null) {
                                webServer.invalidateAllAdminSessions();
                            }
                            replySync(actor, "[GBC] Web 管理员账号已设置为: " + adminUser);
                        } catch (Exception ex) {
                            replySync(actor, "[GBC] " + ex.getMessage());
                        }
                    }
                });
                return;
            case "whitelist":
                handleAdminWhitelist(actor, args);
                return;
            case "points":
                handleAdminPoints(actor, args);
                return;
            case "shop":
                handleAdminShop(actor, args);
                return;
            case "coupon":
                handleAdminCoupon(actor, args);
                return;
            case "db":
                handleAdminDb(actor, args);
                return;
            default:
                sendAdminHelp(actor);
        }
    }

    private void handleAdminDb(final PortablePlatform.CommandActor actor, final String[] args) {
        if (args.length < 3) {
            actor.sendMessage("用法: /gbc admin db <status|migrate> [json|sqlite]");
            return;
        }
        String op = args[2].toLowerCase(Locale.ROOT);
        if ("status".equals(op)) {
            if (repository == null) {
                actor.sendMessage("[GBC] 存储后端未初始化。");
                return;
            }
            PluginSettings s = gbcService.getSettings();
            actor.sendMessage("===== GBC 存储状态 =====");
            actor.sendMessage("当前运行后端: " + repository.getBackendName());
            actor.sendMessage("存储位置: " + repository.getStorageLocation());
            actor.sendMessage("配置项 database.type: " + s.databaseType.configValue()
                    + (s.databaseTypeExplicit ? "" : " (未显式配置)"));
            return;
        }
        if ("migrate".equals(op)) {
            if (args.length != 4) {
                actor.sendMessage("用法: /gbc admin db migrate <json|sqlite>");
                return;
            }
            String rawTarget = args[3].trim().toLowerCase(Locale.ROOT);
            final PluginSettings.DatabaseType targetType;
            if ("json".equals(rawTarget)) {
                targetType = PluginSettings.DatabaseType.JSON;
            } else if ("sqlite".equals(rawTarget)) {
                targetType = PluginSettings.DatabaseType.SQLITE;
            } else {
                actor.sendMessage("[GBC] 不支持的目标后端: " + args[3] + "（仅支持 json 或 sqlite）。");
                return;
            }
            actor.sendMessage("[GBC] 正在向 " + targetType.configValue() + " 存储迁移数据，请稍候...");
            platform.runAsync(new Runnable() {
                @Override
                public void run() {
                    try {
                        StorageFactory.MigrationResult result = StorageFactory.migrate(
                                repository, targetType, platform.getDataDirectory().toFile(),
                                gbcService.getSettings(), julLogger);
                        replySync(actor, "[GBC] 数据迁移完成 (" + result.sourceBackend + " -> " + result.targetBackend + ")："
                                + "玩家 " + result.userCount
                                + "，商品 " + result.shopItemCount
                                + "，兑换码 " + result.couponCount
                                + "，待发货 " + result.pendingDeliveryCount
                                + "，管理员 " + result.adminCount + "。");
                        replySync(actor, "[GBC] 目标路径: " + result.targetLocation);
                        replySync(actor, "[GBC] 请在 config.yml 中设置 database.type: \"" + result.targetBackend + "\" 并重启服务端以生效。");
                    } catch (IllegalArgumentException ex) {
                        replySync(actor, "[GBC] " + ex.getMessage());
                    } catch (SQLException ex) {
                        platform.logWarning("数据迁移失败", ex);
                        replySync(actor, "[GBC] 迁移失败: " + ex.getMessage());
                    }
                }
            });
            return;
        }
        actor.sendMessage("用法: /gbc admin db <status|migrate> [json|sqlite]");
    }

    private void handleAdminWhitelist(final PortablePlatform.CommandActor actor, final String[] args) {
        if (args.length != 4) {
            actor.sendMessage("用法: /gbc admin whitelist <add|ban|unban|del> <玩家名>");
            return;
        }
        final String op = args[2].toLowerCase(Locale.ROOT);
        final String target = args[3];
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok;
                    if ("add".equals(op) || "unban".equals(op)) {
                        ok = gbcService.updateUserStatus(target, "active");
                    } else if ("ban".equals(op)) {
                        ok = gbcService.updateUserStatus(target, "banned");
                        if (ok && webServer != null) {
                            webServer.invalidatePlayerSessions(target);
                        }
                    } else if ("del".equals(op) || "delete".equals(op)) {
                        ok = gbcService.deleteUser(target);
                        if (ok && webServer != null) {
                            webServer.invalidatePlayerSessions(target);
                        }
                    } else {
                        replySync(actor, "支持的操作: add, ban, unban, del");
                        return;
                    }
                    replySync(actor, ok ? "[GBC] 已更新玩家 " + target + " 状态 (" + op + ")。"
                            : "[GBC] 未找到玩家或用户名无效: " + target);
                } catch (SQLException ex) {
                    platform.logWarning("管理白名单失败", ex);
                    replySync(actor, "[GBC] 操作失败，请查看控制台日志。");
                }
            }
        });
    }

    private void handleAdminPoints(final PortablePlatform.CommandActor actor, final String[] args) {
        if (args.length != 5) {
            actor.sendMessage("用法: /gbc admin points <give|set> <玩家名> <数量>");
            return;
        }
        final boolean absolute = "set".equalsIgnoreCase(args[2]);
        if (!absolute && !"give".equalsIgnoreCase(args[2])) {
            actor.sendMessage("用法: /gbc admin points <give|set> <玩家名> <数量>");
            return;
        }
        final String target = args[3];
        final int amount;
        try {
            amount = Integer.parseInt(args[4]);
        } catch (NumberFormatException ex) {
            actor.sendMessage("[GBC] 数量必须为整数。");
            return;
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.UserProfile updated = gbcService.adjustPoints(target, amount, absolute);
                    replySync(actor, updated == null
                            ? "[GBC] 玩家不存在: " + target
                            : "[GBC] 已更新 " + updated.name + " 的积分为 " + updated.points + "。");
                } catch (SQLException ex) {
                    platform.logWarning("修改积分失败", ex);
                    replySync(actor, "[GBC] 修改失败。");
                }
            }
        });
    }

    private void handleAdminShop(final PortablePlatform.CommandActor actor, final String[] args) {
        if (args.length < 7 || !"add".equalsIgnoreCase(args[2])) {
            actor.sendMessage("用法: /gbc admin shop add <物品ID> <数量> <积分> <商品名称>");
            return;
        }
        final String itemId = args[3];
        if (!platform.isValidItemId(itemId)) {
            actor.sendMessage("[GBC] 当前服务端无法识别物品 ID: " + itemId);
            return;
        }
        final int amount;
        final int points;
        try {
            amount = Integer.parseInt(args[4]);
            points = Integer.parseInt(args[5]);
        } catch (NumberFormatException ex) {
            actor.sendMessage("[GBC] 数量与积分必须为整数。");
            return;
        }
        StringBuilder nameBuilder = new StringBuilder();
        for (int i = 6; i < args.length; i++) {
            if (i > 6) {
                nameBuilder.append(' ');
            }
            nameBuilder.append(args[i]);
        }
        final String name = nameBuilder.toString();
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.ShopItem created = gbcService.addShopItem(name, itemId, amount, points, null, "");
                    replySync(actor, "[GBC] 已上架商品: " + created.name
                            + " (" + created.itemId + " x" + created.amount + ", " + created.points + " 积分)");
                } catch (Exception ex) {
                    replySync(actor, "[GBC] 上架失败: " + ex.getMessage());
                }
            }
        });
    }

    private void handleAdminCoupon(final PortablePlatform.CommandActor actor, final String[] args) {
        if (args.length < 5 || !"create".equalsIgnoreCase(args[2])) {
            actor.sendMessage("用法: /gbc admin coupon create <物品ID> <数量> [有效天数=30] [指定玩家]");
            return;
        }
        final String itemId = args[3];
        if (!platform.isValidItemId(itemId)) {
            actor.sendMessage("[GBC] 当前服务端无法识别物品 ID: " + itemId);
            return;
        }
        final int amount;
        final int days;
        try {
            amount = Integer.parseInt(args[4]);
            days = args.length >= 6 ? Integer.parseInt(args[5]) : 30;
        } catch (NumberFormatException ex) {
            actor.sendMessage("[GBC] 数量和有效天数必须为整数。");
            return;
        }
        final String designated = args.length >= 7 ? args[6] : null;
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.CouponRecord coupon = gbcService.createCoupon(
                            null,
                            Collections.singletonList(new Models.CouponReward(itemId, amount)),
                            designated,
                            days,
                            true
                    );
                    replySync(actor, "[GBC] 兑换码已生成: " + coupon.code
                            + " (" + itemId + " x" + amount + ", 有效期 " + days + " 天)");
                } catch (Exception ex) {
                    replySync(actor, "[GBC] 生成失败: " + ex.getMessage());
                }
            }
        });
    }

    public void reloadPluginConfig() throws IOException {
        synchronized (configLock) {
            configStore.load(configFile);
            PluginSettings next = PluginSettings.fromConfig(configStore);
            gbcService.updateSettings(next);
            startOrRestartWeb();
        }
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
            platform.logSevere("启动内嵌 Web 服务失败（请检查端口 " + s.webPort + " 是否被占用）", ex);
        } catch (LinkageError ex) {
            this.webServer = null;
            platform.logWarning("当前 Java 运行时缺少 jdk.httpserver 模块，内嵌 Web 服务已自动降级禁用。", ex);
        }
    }

    private void refreshCachedServerMeta() {
        this.cachedServerVersion = platform.getServerVersion();
        this.cachedServerMotd = platform.getServerMotd();
        this.cachedMaxPlayers = platform.getMaxPlayers();
    }

    private void flushAllOnlineAsync() {
        if (gbcService == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        final List<SessionEntry> batch = new ArrayList<>();
        final List<Long> deltas = new ArrayList<>();
        for (SessionEntry entry : activeSessions.values()) {
            long delta = now - entry.lastFlushAt;
            if (delta >= 5_000L) {
                entry.lastFlushAt = now;
                batch.add(entry);
                deltas.add(delta);
            }
        }
        platform.runAsync(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < batch.size(); i++) {
                    try {
                        gbcService.addOnlineTime(batch.get(i).playerName, deltas.get(i));
                    } catch (SQLException ex) {
                        platform.logWarning("定时刷盘在线时长失败: " + batch.get(i).playerName, ex);
                    }
                }
                try {
                    gbcService.flushStorage();
                } catch (SQLException ex) {
                    platform.logWarning("定时刷盘存储失败", ex);
                }
            }
        });
    }

    private void flushAllOnDisable() {
        if (gbcService == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (SessionEntry entry : activeSessions.values()) {
            long delta = now - entry.lastFlushAt;
            if (delta > 0L) {
                try {
                    gbcService.addOnlineTime(entry.playerName, delta);
                } catch (SQLException ex) {
                    platform.logWarning("停服刷盘在线时长失败: " + entry.playerName, ex);
                }
            }
        }
        activeSessions.clear();
        try {
            gbcService.flushStorage();
        } catch (SQLException ex) {
            platform.logWarning("停服刷盘存储失败", ex);
        }
    }

    private void replySync(final PortablePlatform.CommandActor actor, final String message) {
        platform.runSync(new Runnable() {
            @Override
            public void run() {
                actor.sendMessage(message);
            }
        });
    }

    private void sendHelp(PortablePlatform.CommandActor actor) {
        actor.sendMessage("===== GBCServerPlugin 指令帮助 =====");
        actor.sendMessage("/gbc sign - 每日签到领取积分");
        actor.sendMessage("/gbc shop - 查看积分商城商品列表");
        actor.sendMessage("/gbc buy <商品ID> - 购买商城商品");
        actor.sendMessage("/gbc claim - 主动领取暂存的待发物品");
        actor.sendMessage("/gbc profile - 查看个人积分、签到与在线时长");
        actor.sendMessage("/gbc top [points|time] - 查看积分/在线时长排行榜");
        actor.sendMessage("/gbc passwd <密码> - 首次设置内嵌 Web 门户登录密码");
        actor.sendMessage("/coupon <兑换码> - 兑换物品礼包");
        if (actor.hasPermission("gbc.admin")) {
            actor.sendMessage("/gbc admin - 查看管理员指令");
        }
    }

    private void sendAdminHelp(PortablePlatform.CommandActor actor) {
        actor.sendMessage("===== GBC 管理员指令 =====");
        actor.sendMessage("/gbc admin reload - 重载 config.yml");
        actor.sendMessage("/gbc admin webpass <用户名> <密码> - 设置 Web 管理员账号");
        actor.sendMessage("/gbc admin whitelist <add|ban|unban|del> <玩家> - 管理白名单与封禁");
        actor.sendMessage("/gbc admin points <give|set> <玩家> <数量> - 发放或设置积分");
        actor.sendMessage("/gbc admin shop add <物品ID> <数量> <积分> <名称> - 上架商城物品");
        actor.sendMessage("/gbc admin coupon create <物品ID> <数量> [天数] [指定玩家] - 生成兑换码");
        actor.sendMessage("/gbc admin db status - 查看当前存储后端与路径");
        actor.sendMessage("/gbc admin db migrate <json|sqlite> - 无损迁移数据到目标后端");
    }

    public static String formatDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        return hours + " 小时 " + mins + " 分钟";
    }

    // ==================== ServerBridge 实现 ====================

    @Override
    public Models.ServerSnapshot captureServerSnapshot() {
        PluginSettings s = gbcService.getSettings();
        List<String> names = new ArrayList<>();
        for (SessionEntry entry : activeSessions.values()) {
            if (entry != null && entry.playerName != null) {
                names.add(entry.playerName);
            }
        }
        return new Models.ServerSnapshot(
                s.serverName,
                cachedServerVersion,
                cachedServerMotd,
                names.size(),
                cachedMaxPlayers,
                names,
                s.whitelistMode.name().toLowerCase(Locale.ROOT),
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
        return platform.listServerItemIds();
    }

    @Override
    public boolean isValidMaterial(String itemId) {
        return platform.isValidItemId(itemId);
    }

    @Override
    public void triggerDeliveryIfOnline(final String playerName) {
        if (playerName == null || playerName.trim().isEmpty()) {
            return;
        }
        platform.runSync(new Runnable() {
            @Override
            public void run() {
                UUID id = platform.findOnlinePlayerId(playerName.trim());
                if (id != null) {
                    flushPendingForPlayer(id, playerName.trim());
                }
            }
        });
    }

    @Override
    public PluginSettings updateConfigFromWeb(JSONObject patch) {
        synchronized (configLock) {
            PluginSettings next = PluginSettings.applyWebPatch(configStore, patch);
            try {
                configStore.save(configFile);
            } catch (IOException ex) {
                platform.logWarning("保存 config.yml 失败", ex);
            }
            gbcService.updateSettings(next);
            return next;
        }
    }
}

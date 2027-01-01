package com.gbc.server.listener;

import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 原生玩家事件监听器：白名单准入、自动建档、在线时长统计、离线购买/兑换码自动补发。
 */
public final class PlayerEventListener implements Listener {
    private static final class SessionEntry {
        final String playerName;
        volatile long lastFlushAt;

        SessionEntry(String playerName, long lastFlushAt) {
            this.playerName = playerName;
            this.lastFlushAt = lastFlushAt;
        }
    }

    private final GbcService service;
    private final ItemDeliveryService deliveryService;
    private final SchedulerCompat scheduler;
    private final Logger logger;
    private final Map<UUID, SessionEntry> activeSessions = new ConcurrentHashMap<>();

    public PlayerEventListener(GbcService service, ItemDeliveryService deliveryService,
                               SchedulerCompat scheduler, Logger logger) {
        this.service = service;
        this.deliveryService = deliveryService;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
        if (service.getSettings().whitelistMode == PluginSettings.WhitelistMode.OFF) {
            return;
        }
        if (!event.isAsynchronous()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "白名单服务暂不可用，请稍后重试。");
            return;
        }
        try {
            Models.WhitelistCheckResult result = service.checkPreLogin(event.getName());
            if (!result.allowed) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_WHITELIST, ChatColor.RED + result.reason);
            }
        } catch (SQLException ex) {
            logger.log(Level.WARNING, "检查玩家白名单失败: " + event.getName(), ex);
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, ChatColor.RED + "白名单校验异常，请稍后重试。");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        final UUID playerId = player.getUniqueId();
        final String playerName = player.getName();
        activeSessions.put(playerId, new SessionEntry(playerName, System.currentTimeMillis()));

        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    if (service.getSettings().autoCreateUserOnJoin) {
                        service.ensurePlayerExists(playerName, playerId);
                    }
                    deliveryService.flushPendingForPlayer(player);
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "初始化玩家数据失败: " + playerName, ex);
                }
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        final SessionEntry entry = activeSessions.remove(player.getUniqueId());
        if (entry == null) {
            return;
        }
        final long delta = Math.max(0L, System.currentTimeMillis() - entry.lastFlushAt);
        if (delta <= 0L) {
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    service.addOnlineTime(entry.playerName, delta);
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "保存玩家在线时长失败: " + entry.playerName, ex);
                }
            }
        });
    }

    public void seedOnlinePlayers(Iterable<? extends Player> players) {
        long now = System.currentTimeMillis();
        for (Player player : players) {
            if (player != null && player.isOnline()) {
                activeSessions.putIfAbsent(player.getUniqueId(), new SessionEntry(player.getName(), now));
            }
        }
    }

    public List<String> getOnlinePlayerNamesSnapshot() {
        List<String> names = new ArrayList<>();
        for (SessionEntry entry : activeSessions.values()) {
            if (entry != null && entry.playerName != null) {
                names.add(entry.playerName);
            }
        }
        return names;
    }

    /**
     * 定时异步将所有在线玩家的累计在线时长及脏存储数据刷盘。
     */
    public void flushAllOnlineAsync() {
        final long now = System.currentTimeMillis();
        final List<PendingFlush> batch = new ArrayList<>();
        for (SessionEntry entry : activeSessions.values()) {
            long prev = entry.lastFlushAt;
            long delta = now - prev;
            if (delta >= 5_000L) {
                entry.lastFlushAt = now;
                batch.add(new PendingFlush(entry.playerName, delta));
            }
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                for (PendingFlush item : batch) {
                    try {
                        service.addOnlineTime(item.playerName, item.deltaMs);
                    } catch (SQLException ex) {
                        logger.log(Level.WARNING, "定时刷盘在线时长失败: " + item.playerName, ex);
                    }
                }
                try {
                    service.flushStorage();
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "定时刷盘存储失败", ex);
                }
            }
        });
    }

    /**
     * 停服时同步将剩余在线时长落盘。
     */
    public void flushAllOnDisable() {
        long now = System.currentTimeMillis();
        for (SessionEntry entry : activeSessions.values()) {
            long delta = now - entry.lastFlushAt;
            if (delta > 0L) {
                try {
                    service.addOnlineTime(entry.playerName, delta);
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "停服刷盘在线时长失败: " + entry.playerName, ex);
                }
            }
        }
        activeSessions.clear();
        try {
            service.flushStorage();
        } catch (SQLException ex) {
            logger.log(Level.WARNING, "停服刷盘存储失败", ex);
        }
    }

    private static final class PendingFlush {
        final String playerName;
        final long deltaMs;

        PendingFlush(String playerName, long deltaMs) {
            this.playerName = playerName;
            this.deltaMs = deltaMs;
        }
    }
}

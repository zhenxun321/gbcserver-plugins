package com.gbc.server.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.logging.Level;

/**
 * 低版本 Bukkit / Spigot / Paper (1.8.8 – 1.12.2) 调度器封装。
 */
public final class SchedulerCompat {
    private final Plugin plugin;

    public SchedulerCompat(Plugin plugin) {
        this.plugin = plugin;
    }

    public boolean isFoliaServer() {
        return false;
    }

    public void runAsync(Runnable task) {
        runAsync(task, null);
    }

    public void runAsync(Runnable task, Runnable onRejected) {
        if (!plugin.isEnabled()) {
            safeRun(onRejected);
            return;
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING, "Bukkit 异步调度执行失败", ex);
            safeRun(onRejected);
        }
    }

    public void runSync(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public void runPlayerTask(Player player, Runnable task) {
        runPlayerTask(player, task, null);
    }

    public void runPlayerTask(Player player, Runnable task, Runnable onRetired) {
        if (!plugin.isEnabled()) {
            safeRun(onRetired);
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING, "Bukkit 玩家主线程调度执行失败", ex);
            safeRun(onRetired);
        }
    }

    public void runSyncTimer(Runnable task, long delayTicks, long periodTicks) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTaskTimer(plugin, task, Math.max(1L, delayTicks), Math.max(1L, periodTicks));
    }

    private static void safeRun(Runnable r) {
        if (r != null) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }
}

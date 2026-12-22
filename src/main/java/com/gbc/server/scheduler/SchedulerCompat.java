package com.gbc.server.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Bukkit / Spigot / Paper / Purpur / Leaves / Folia 统一调度兼容层。
 * 通过反射检测 Folia 区域调度器，在非 Folia 服务端自动回退到标准 BukkitScheduler。
 */
public final class SchedulerCompat {
    private final Plugin plugin;
    private final boolean foliaServer;
    private final Method getAsyncSchedulerMethod;
    private final Method asyncRunNowMethod;
    private final Method getGlobalRegionSchedulerMethod;
    private final Method globalExecuteMethod;
    private final Method globalRunAtFixedRateMethod;
    private final Method getEntitySchedulerMethod;
    private final Method entityRunMethod;

    public SchedulerCompat(Plugin plugin) {
        this.plugin = plugin;
        boolean detected = false;
        Method mAsync = null;
        Method mAsyncRun = null;
        Method mGlobal = null;
        Method mGlobalExec = null;
        Method mGlobalFixed = null;
        Method mEntity = null;
        Method mEntityRun = null;
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            mAsync = Bukkit.class.getMethod("getAsyncScheduler");
            Object asyncScheduler = mAsync.invoke(null);
            mAsyncRun = asyncScheduler.getClass().getMethod("runNow", Plugin.class, Consumer.class);

            mGlobal = Bukkit.class.getMethod("getGlobalRegionScheduler");
            Object globalScheduler = mGlobal.invoke(null);
            mGlobalExec = globalScheduler.getClass().getMethod("execute", Plugin.class, Runnable.class);
            mGlobalFixed = globalScheduler.getClass().getMethod(
                    "runAtFixedRate", Plugin.class, Consumer.class, long.class, long.class);

            mEntity = Entity.class.getMethod("getScheduler");
            Class<?> entitySchedulerClass = mEntity.getReturnType();
            mEntityRun = entitySchedulerClass.getMethod("run", Plugin.class, Consumer.class, Runnable.class);
            detected = true;
        } catch (Throwable ignored) {
            detected = false;
        }
        this.foliaServer = detected;
        this.getAsyncSchedulerMethod = mAsync;
        this.asyncRunNowMethod = mAsyncRun;
        this.getGlobalRegionSchedulerMethod = mGlobal;
        this.globalExecuteMethod = mGlobalExec;
        this.globalRunAtFixedRateMethod = mGlobalFixed;
        this.getEntitySchedulerMethod = mEntity;
        this.entityRunMethod = mEntityRun;
    }

    public boolean isFoliaServer() {
        return foliaServer;
    }

    public void runAsync(Runnable task) {
        runAsync(task, null);
    }

    public void runAsync(Runnable task, Runnable onRejected) {
        if (!plugin.isEnabled()) {
            safeRun(onRejected);
            return;
        }
        if (foliaServer) {
            try {
                Object scheduler = getAsyncSchedulerMethod.invoke(null);
                asyncRunNowMethod.invoke(scheduler, plugin, asTaskConsumer(task));
            } catch (Throwable ex) {
                plugin.getLogger().log(Level.WARNING, "Folia 异步调度执行失败", ex);
                safeRun(onRejected);
            }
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
        if (foliaServer) {
            try {
                Object scheduler = getGlobalRegionSchedulerMethod.invoke(null);
                globalExecuteMethod.invoke(scheduler, plugin, task);
            } catch (Throwable ex) {
                plugin.getLogger().log(Level.WARNING, "Folia 全局区域调度执行失败", ex);
            }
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
        if (foliaServer) {
            if (player == null) {
                runSync(task);
                return;
            }
            try {
                Object scheduler = getEntitySchedulerMethod.invoke(player);
                Object scheduled = entityRunMethod.invoke(scheduler, plugin, asTaskConsumer(task), onRetired);
                // Folia: 若实体在调度前已注销，EntityScheduler.run 返回 null 且不会回调 retired
                if (scheduled == null) {
                    safeRun(onRetired);
                }
            } catch (Throwable ex) {
                plugin.getLogger().log(Level.WARNING, "Folia 实体调度执行失败", ex);
                safeRun(onRetired);
            }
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
        if (foliaServer) {
            try {
                Object scheduler = getGlobalRegionSchedulerMethod.invoke(null);
                globalRunAtFixedRateMethod.invoke(
                        scheduler, plugin, asTaskConsumer(task), Math.max(1L, delayTicks), Math.max(1L, periodTicks));
            } catch (Throwable ex) {
                plugin.getLogger().log(Level.WARNING, "Folia 定时任务调度失败", ex);
            }
            return;
        }
        Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
    }

    private static void safeRun(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (Throwable ignored) {
            // 清理回调异常不向外扩散
        }
    }

    private static Consumer<Object> asTaskConsumer(final Runnable task) {
        return new Consumer<Object>() {
            @Override
            public void accept(Object ignored) {
                task.run();
            }
        };
    }
}

package com.gbc.server.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.function.Consumer;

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
        if (foliaServer) {
            try {
                Object scheduler = getAsyncSchedulerMethod.invoke(null);
                asyncRunNowMethod.invoke(scheduler, plugin, asTaskConsumer(task));
                return;
            } catch (Throwable ignored) {
                // 回退至标准 Bukkit 调度器
            }
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
    }

    public void runSync(Runnable task) {
        if (foliaServer) {
            try {
                Object scheduler = getGlobalRegionSchedulerMethod.invoke(null);
                globalExecuteMethod.invoke(scheduler, plugin, task);
                return;
            } catch (Throwable ignored) {
                // 回退至标准 Bukkit 调度器
            }
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public void runPlayerTask(Player player, Runnable task) {
        if (foliaServer && player != null) {
            try {
                Object scheduler = getEntitySchedulerMethod.invoke(player);
                entityRunMethod.invoke(scheduler, plugin, asTaskConsumer(task), null);
                return;
            } catch (Throwable ignored) {
                // 回退至标准 Bukkit 调度器
            }
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public void runSyncTimer(Runnable task, long delayTicks, long periodTicks) {
        if (foliaServer) {
            try {
                Object scheduler = getGlobalRegionSchedulerMethod.invoke(null);
                globalRunAtFixedRateMethod.invoke(
                        scheduler, plugin, asTaskConsumer(task), Math.max(1L, delayTicks), Math.max(1L, periodTicks));
                return;
            } catch (Throwable ignored) {
                // 回退至标准 Bukkit 调度器
            }
        }
        Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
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

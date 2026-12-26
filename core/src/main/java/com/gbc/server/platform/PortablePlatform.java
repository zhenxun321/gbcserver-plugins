package com.gbc.server.platform;

import com.gbc.server.model.Models;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * 跨平台服务端适配器接口（供 SpongeAPI 7/8/14 共享 PortableRuntime 使用）。
 */
public interface PortablePlatform {
    interface CommandActor {
        boolean isPlayer();

        UUID getPlayerId();

        String getName();

        boolean hasPermission(String permission);

        void sendMessage(String message);
    }

    Path getDataDirectory();

    String getPluginVersion();

    String getServerVersion();

    String getServerMotd();

    int getMaxPlayers();

    void runAsync(Runnable task);

    void runSync(Runnable task);

    void scheduleSyncRepeating(Runnable task, long delaySeconds, long periodSeconds);

    void cancelScheduledTasks();

    boolean isPlayerOnline(UUID playerId);

    UUID findOnlinePlayerId(String playerName);

    void sendPlayerMessage(UUID playerId, String message);

    List<String> listServerItemIds();

    boolean isValidItemId(String itemId);

    /**
     * 在主线程中尝试向在线玩家发放单个待领记录。返回 true 表示已成功发放并可核销。
     */
    boolean deliverItemsSync(UUID playerId, Models.PendingDelivery delivery, int maxAllowed);

    void logInfo(String message);

    void logWarning(String message, Throwable ex);

    void logSevere(String message, Throwable ex);
}

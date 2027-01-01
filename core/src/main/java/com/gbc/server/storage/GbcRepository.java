package com.gbc.server.storage;

import com.gbc.server.model.Models;

import java.sql.SQLException;
import java.util.List;

/**
 * 领域级原子存储接口，统一抽象默认 JSON 文件存储与可选 SQLite 存储后端。
 * 密码哈希与校验等耗时计算由上层 GbcService 在锁外完成，仓储层仅负责原子读写与落盘。
 */
public interface GbcRepository extends AutoCloseable {

    final class AuthSnapshot {
        public final long userId;
        public final String passwordHash;
        public final String status;

        public AuthSnapshot(long userId, String passwordHash, String status) {
            this.userId = userId;
            this.passwordHash = passwordHash;
            this.status = status;
        }
    }

    String getBackendName();

    String getStorageLocation();

    // ==================== 玩家账户与白名单 ====================

    Models.UserProfile ensurePlayerExists(String trimmedName, String nameKey, String uuidStr,
                                          boolean hasRealUuid, String fallbackOfflineUuid,
                                          long now, String nowIso) throws SQLException;

    Models.UserProfile registerPlayer(String trimmedName, String nameKey, String offlineUuid,
                                      String passwordHash, String safeStatus,
                                      long now, String nowIso) throws SQLException;

    AuthSnapshot findPlayerAuthSnapshot(String nameKey) throws SQLException;

    Models.UserProfile commitWebLogin(long userId, long authUntil, long now, String nowIso) throws SQLException;

    void setPlayerPassword(String trimmedName, String nameKey, String offlineUuid,
                           String hash, long now, String nowIso) throws SQLException;

    void clearPlayerWebAuth(String nameKey, long now) throws SQLException;

    boolean updatePlayerPasswordCas(long userId, String expectedOldHash, String nextHash, long now) throws SQLException;

    Models.UserProfile getUserByNameKey(String nameKey) throws SQLException;

    int countUsers() throws SQLException;

    List<Models.UserProfile> listUsersPage(int limit, int offset) throws SQLException;

    int countUsersFiltered(String query, String status) throws SQLException;

    List<Models.UserProfile> listUsersFiltered(String query, String status, int limit, int offset) throws SQLException;

    Models.OverviewStats getOverviewStats() throws SQLException;

    boolean updateUserStatus(String trimmedName, String nameKey, String offlineUuid,
                             String safeStatus, boolean canAutoCreateActive,
                             long now, String nowIso) throws SQLException;

    boolean deleteUser(String nameKey) throws SQLException;

    Models.UserProfile adjustPoints(String nameKey, int delta, boolean absolute, long now) throws SQLException;

    // ==================== 每日签到 ====================

    Models.SignInResult signIn(String trimmedName, String nameKey, String offlineUuid, boolean validUsername,
                               String todayStr, String yesterdayStr,
                               int basePoints, int streakBonusPerDay, int maxStreakBonus,
                               long now, String nowIso) throws SQLException;

    List<String> getSignHistory(String nameKey, int limit) throws SQLException;

    // ==================== 积分商城 ====================

    List<Models.ShopItem> listShopItems() throws SQLException;

    Models.ShopItem addShopItem(String id, String name, String itemId, int amount,
                                int points, Integer stock, String description, String nowIso) throws SQLException;

    Models.ShopItem updateShopItem(String id, String name, String itemId, int amount,
                                   int points, Integer stock, String description, String nowIso) throws SQLException;

    boolean deleteShopItem(String itemIdKey) throws SQLException;

    Models.PurchaseResult purchaseShopItem(String nameKey, String shopItemId, long now, String nowIso) throws SQLException;

    // ==================== 兑换码系统 ====================

    Models.CouponRecord createCoupon(String code, String type, String designatedPlayer,
                                     String expiresIso, boolean oneTimeUse, String createdIso,
                                     long now, List<Models.CouponReward> rewards) throws SQLException;

    int countCoupons() throws SQLException;

    List<Models.CouponRecord> listCouponsPage(int limit, int offset) throws SQLException;

    boolean deleteCoupon(String code) throws SQLException;

    Models.RedeemResult redeemCoupon(String trimmedUsername, String nameKey, String code, long now) throws SQLException;

    // ==================== 待发货防丢账本 ====================

    List<Models.PendingDelivery> getPendingDeliveries(String nameKey) throws SQLException;

    boolean completePendingDelivery(long deliveryId) throws SQLException;

    // ==================== 在线时长与排行榜 ====================

    void addOnlineTime(String nameKey, long deltaMs, long now) throws SQLException;

    List<Models.LeaderboardEntry> getLeaderboard(boolean byTime, int limit) throws SQLException;

    // ==================== Web 管理员账户 ====================

    boolean hasAdminUser() throws SQLException;

    void setAdminAccount(String username, String passwordHash, long now) throws SQLException;

    String findAdminPasswordHash(String username) throws SQLException;

    boolean updateAdminPasswordCas(String username, String expectedOldHash, String nextHash, long now) throws SQLException;

    // ==================== 迁移与生命周期 ====================

    StorageSnapshot exportSnapshot() throws SQLException;

    void importSnapshot(StorageSnapshot snapshot) throws SQLException;

    void flush() throws SQLException;

    @Override
    void close();
}

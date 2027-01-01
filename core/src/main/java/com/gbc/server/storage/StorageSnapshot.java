package com.gbc.server.storage;

import com.gbc.server.model.Models;

import java.util.Collections;
import java.util.List;

/**
 * 完整数据库快照模型，用于 JSON 与 SQLite 后端之间的无损数据迁移。
 */
public final class StorageSnapshot {
    public final List<UserRecord> users;
    public final List<ShopItemRecord> shopItems;
    public final List<CouponFullRecord> coupons;
    public final List<PendingDeliveryRecord> pendingDeliveries;
    public final List<AdminUserRecord> adminUsers;

    public StorageSnapshot(List<UserRecord> users,
                           List<ShopItemRecord> shopItems,
                           List<CouponFullRecord> coupons,
                           List<PendingDeliveryRecord> pendingDeliveries,
                           List<AdminUserRecord> adminUsers) {
        this.users = users == null ? Collections.<UserRecord>emptyList() : users;
        this.shopItems = shopItems == null ? Collections.<ShopItemRecord>emptyList() : shopItems;
        this.coupons = coupons == null ? Collections.<CouponFullRecord>emptyList() : coupons;
        this.pendingDeliveries = pendingDeliveries == null ? Collections.<PendingDeliveryRecord>emptyList() : pendingDeliveries;
        this.adminUsers = adminUsers == null ? Collections.<AdminUserRecord>emptyList() : adminUsers;
    }

    public static final class SignHistoryRecord {
        public final String signDate;
        public final long signedAt;

        public SignHistoryRecord(String signDate, long signedAt) {
            this.signDate = signDate;
            this.signedAt = signedAt;
        }
    }

    public static final class UserRecord {
        public final long id;
        public final String name;
        public final String nameKey;
        public final String uuid;
        public final String passwordHash;
        public final String status;
        public final String joinDate;
        public final long onlineTimeMs;
        public final String lastLogin;
        public final long authorizedUntil;
        public final long createdAt;
        public final long updatedAt;
        public final int totalDays;
        public final int consecutiveDays;
        public final String lastSign;
        public final int points;
        public final long signUpdatedAt;
        public final List<SignHistoryRecord> signHistory;

        public UserRecord(long id, String name, String nameKey, String uuid, String passwordHash,
                          String status, String joinDate, long onlineTimeMs, String lastLogin,
                          long authorizedUntil, long createdAt, long updatedAt,
                          int totalDays, int consecutiveDays, String lastSign, int points,
                          long signUpdatedAt, List<SignHistoryRecord> signHistory) {
            this.id = id;
            this.name = name;
            this.nameKey = nameKey;
            this.uuid = uuid;
            this.passwordHash = passwordHash == null ? "" : passwordHash;
            this.status = status;
            this.joinDate = joinDate;
            this.onlineTimeMs = Math.max(0L, onlineTimeMs);
            this.lastLogin = lastLogin;
            this.authorizedUntil = authorizedUntil;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.totalDays = Math.max(0, totalDays);
            this.consecutiveDays = Math.max(0, consecutiveDays);
            this.lastSign = lastSign;
            this.points = Math.max(0, points);
            this.signUpdatedAt = signUpdatedAt;
            this.signHistory = signHistory == null ? Collections.<SignHistoryRecord>emptyList() : signHistory;
        }
    }

    public static final class ShopItemRecord {
        public final String id;
        public final String name;
        public final String itemId;
        public final int amount;
        public final int points;
        public final Integer stock;
        public final String description;
        public final String createdAt;
        public final String updatedAt;

        public ShopItemRecord(String id, String name, String itemId, int amount, int points,
                              Integer stock, String description, String createdAt, String updatedAt) {
            this.id = id;
            this.name = name;
            this.itemId = itemId;
            this.amount = amount;
            this.points = points;
            this.stock = stock;
            this.description = description == null ? "" : description;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt == null ? createdAt : updatedAt;
        }
    }

    public static final class CouponUsageRecord {
        public final String usernameKey;
        public final String username;
        public final long usedAt;

        public CouponUsageRecord(String usernameKey, String username, long usedAt) {
            this.usernameKey = usernameKey;
            this.username = username;
            this.usedAt = usedAt;
        }
    }

    public static final class CouponFullRecord {
        public final String code;
        public final String type;
        public final String designatedPlayer;
        public final String expiresAt;
        public final boolean oneTimeUse;
        public final boolean used;
        public final String createdAt;
        public final long updatedAt;
        public final List<Models.CouponReward> items;
        public final List<CouponUsageRecord> usages;

        public CouponFullRecord(String code, String type, String designatedPlayer, String expiresAt,
                                boolean oneTimeUse, boolean used, String createdAt, long updatedAt,
                                List<Models.CouponReward> items, List<CouponUsageRecord> usages) {
            this.code = code;
            this.type = type;
            this.designatedPlayer = designatedPlayer;
            this.expiresAt = expiresAt;
            this.oneTimeUse = oneTimeUse;
            this.used = used;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.items = items == null ? Collections.<Models.CouponReward>emptyList() : items;
            this.usages = usages == null ? Collections.<CouponUsageRecord>emptyList() : usages;
        }
    }

    public static final class PendingDeliveryRecord {
        public final long id;
        public final String playerNameKey;
        public final String playerName;
        public final String sourceLabel;
        public final List<Models.CouponReward> items;
        public final long createdAt;

        public PendingDeliveryRecord(long id, String playerNameKey, String playerName,
                                     String sourceLabel, List<Models.CouponReward> items, long createdAt) {
            this.id = id;
            this.playerNameKey = playerNameKey;
            this.playerName = playerName;
            this.sourceLabel = sourceLabel;
            this.items = items == null ? Collections.<Models.CouponReward>emptyList() : items;
            this.createdAt = createdAt;
        }
    }

    public static final class AdminUserRecord {
        public final String username;
        public final String passwordHash;
        public final long updatedAt;

        public AdminUserRecord(String username, String passwordHash, long updatedAt) {
            this.username = username;
            this.passwordHash = passwordHash;
            this.updatedAt = updatedAt;
        }
    }
}

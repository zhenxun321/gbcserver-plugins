package com.gbc.server.model;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * 核心领域数据模型，统一供游戏内指令/GUI 与内嵌 Web API 复用。
 */
public final class Models {
    private Models() {
    }

    public static final class UserProfile {
        public final long id;
        public final String name;
        public final String uuid;
        public final String status;
        public final String joinDate;
        public final long onlineTimeMs;
        public final String lastLogin;
        public final long authorizedUntil;
        public final int totalDays;
        public final int consecutiveDays;
        public final String lastSign;
        public final int points;
        public final boolean hasPassword;

        public UserProfile(long id, String name, String uuid, String status, String joinDate,
                           long onlineTimeMs, String lastLogin, long authorizedUntil,
                           int totalDays, int consecutiveDays, String lastSign, int points,
                           boolean hasPassword) {
            this.id = id;
            this.name = name;
            this.uuid = uuid;
            this.status = status;
            this.joinDate = joinDate;
            this.onlineTimeMs = onlineTimeMs;
            this.lastLogin = lastLogin;
            this.authorizedUntil = authorizedUntil;
            this.totalDays = totalDays;
            this.consecutiveDays = consecutiveDays;
            this.lastSign = lastSign;
            this.points = points;
            this.hasPassword = hasPassword;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("name", name);
            obj.put("uuid", uuid);
            obj.put("status", status);
            obj.put("joinDate", joinDate);
            obj.put("onlineTimeMs", onlineTimeMs);
            obj.put("lastLogin", lastLogin == null ? "" : lastLogin);
            obj.put("authorizedUntil", authorizedUntil);
            obj.put("totalDays", totalDays);
            obj.put("consecutiveDays", consecutiveDays);
            obj.put("lastSign", lastSign == null ? "" : lastSign);
            obj.put("points", points);
            obj.put("hasPassword", hasPassword);
            return obj;
        }
    }

    public static final class ShopItem {
        public final String id;
        public final String name;
        public final String itemId;
        public final int amount;
        public final int points;
        public final Integer stock; // null 表示无限库存
        public final String description;
        public final String createdAt;

        public ShopItem(String id, String name, String itemId, int amount, int points,
                        Integer stock, String description, String createdAt) {
            this.id = id;
            this.name = name;
            this.itemId = itemId;
            this.amount = amount;
            this.points = points;
            this.stock = stock;
            this.description = description == null ? "" : description;
            this.createdAt = createdAt == null ? "" : createdAt;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("name", name);
            obj.put("itemId", itemId);
            obj.put("amount", amount);
            obj.put("points", points);
            obj.put("stock", stock == null ? JSONObject.NULL : stock);
            obj.put("description", description);
            obj.put("createdAt", createdAt);
            return obj;
        }
    }

    public static final class CouponReward {
        public final String itemId;
        public final int amount;

        public CouponReward(String itemId, int amount) {
            this.itemId = itemId;
            this.amount = amount;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("itemId", itemId);
            obj.put("amount", amount);
            return obj;
        }
    }

    public static final class CouponRecord {
        public final String code;
        public final String type;
        public final String designatedPlayer;
        public final String expiresAt;
        public final boolean oneTimeUse;
        public final boolean used;
        public final String createdAt;
        public final List<CouponReward> items;

        public CouponRecord(String code, String type, String designatedPlayer, String expiresAt,
                            boolean oneTimeUse, boolean used, String createdAt, List<CouponReward> items) {
            this.code = code;
            this.type = type;
            this.designatedPlayer = designatedPlayer == null ? "" : designatedPlayer;
            this.expiresAt = expiresAt;
            this.oneTimeUse = oneTimeUse;
            this.used = used;
            this.createdAt = createdAt;
            this.items = items == null ? Collections.<CouponReward>emptyList() : items;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("code", code);
            obj.put("type", type);
            obj.put("designatedPlayer", designatedPlayer);
            obj.put("expiresAt", expiresAt);
            obj.put("oneTimeUse", oneTimeUse);
            obj.put("used", used);
            obj.put("createdAt", createdAt);
            JSONArray arr = new JSONArray();
            for (CouponReward r : items) {
                arr.put(r.toJson());
            }
            obj.put("items", arr);
            return obj;
        }
    }

    public static final class PendingDelivery {
        public final long id;
        public final String playerName;
        public final String sourceLabel;
        public final List<CouponReward> items;
        public final long createdAt;

        public PendingDelivery(long id, String playerName, String sourceLabel,
                               List<CouponReward> items, long createdAt) {
            this.id = id;
            this.playerName = playerName;
            this.sourceLabel = sourceLabel;
            this.items = items;
            this.createdAt = createdAt;
        }
    }

    public static final class SignInResult {
        public final boolean success;
        public final String message;
        public final int pointsEarned;
        public final int totalPoints;
        public final int totalDays;
        public final int consecutiveDays;
        public final String signDate;

        public SignInResult(boolean success, String message, int pointsEarned, int totalPoints,
                            int totalDays, int consecutiveDays, String signDate) {
            this.success = success;
            this.message = message;
            this.pointsEarned = pointsEarned;
            this.totalPoints = totalPoints;
            this.totalDays = totalDays;
            this.consecutiveDays = consecutiveDays;
            this.signDate = signDate;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("success", success);
            obj.put("message", message);
            obj.put("pointsEarned", pointsEarned);
            obj.put("totalPoints", totalPoints);
            obj.put("totalDays", totalDays);
            obj.put("consecutiveDays", consecutiveDays);
            obj.put("signDate", signDate == null ? "" : signDate);
            return obj;
        }
    }

    public static final class PurchaseResult {
        public final boolean success;
        public final String message;
        public final int remainingPoints;
        public final long deliveryId;
        public final List<CouponReward> rewards;

        public PurchaseResult(boolean success, String message, int remainingPoints,
                              long deliveryId, List<CouponReward> rewards) {
            this.success = success;
            this.message = message;
            this.remainingPoints = remainingPoints;
            this.deliveryId = deliveryId;
            this.rewards = rewards == null ? Collections.<CouponReward>emptyList() : rewards;
        }
    }

    public static final class RedeemResult {
        public final boolean success;
        public final String message;
        public final long deliveryId;
        public final List<CouponReward> rewards;

        public RedeemResult(boolean success, String message, long deliveryId, List<CouponReward> rewards) {
            this.success = success;
            this.message = message;
            this.deliveryId = deliveryId;
            this.rewards = rewards == null ? Collections.<CouponReward>emptyList() : rewards;
        }
    }

    public static final class LeaderboardEntry {
        public final int rank;
        public final String name;
        public final int points;
        public final int totalDays;
        public final long onlineTimeMs;

        public LeaderboardEntry(int rank, String name, int points, int totalDays, long onlineTimeMs) {
            this.rank = rank;
            this.name = name;
            this.points = points;
            this.totalDays = totalDays;
            this.onlineTimeMs = onlineTimeMs;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("rank", rank);
            obj.put("name", name);
            obj.put("points", points);
            obj.put("totalDays", totalDays);
            obj.put("onlineTimeMs", onlineTimeMs);
            return obj;
        }
    }

    public static final class WhitelistCheckResult {
        public final boolean allowed;
        public final String reason;

        public WhitelistCheckResult(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }

        public static WhitelistCheckResult allow() {
            return new WhitelistCheckResult(true, "");
        }

        public static WhitelistCheckResult deny(String reason) {
            return new WhitelistCheckResult(false, reason);
        }
    }

    public static final class ServerSnapshot {
        public final String serverName;
        public final String version;
        public final String motd;
        public final int onlinePlayers;
        public final int maxPlayers;
        public final List<String> playerNames;
        public final String whitelistMode;
        public final boolean shopEnabled;
        public final boolean signInEnabled;
        public final boolean couponEnabled;
        public final boolean leaderboardEnabled;
        public final boolean allowRegistration;
        public final boolean defaultAdminPath;

        public ServerSnapshot(String serverName, String version, String motd,
                              int onlinePlayers, int maxPlayers, List<String> playerNames,
                              String whitelistMode, boolean shopEnabled, boolean signInEnabled,
                              boolean couponEnabled, boolean leaderboardEnabled,
                              boolean allowRegistration) {
            this(serverName, version, motd, onlinePlayers, maxPlayers, playerNames,
                    whitelistMode, shopEnabled, signInEnabled, couponEnabled,
                    leaderboardEnabled, allowRegistration, true);
        }

        public ServerSnapshot(String serverName, String version, String motd,
                              int onlinePlayers, int maxPlayers, List<String> playerNames,
                              String whitelistMode, boolean shopEnabled, boolean signInEnabled,
                              boolean couponEnabled, boolean leaderboardEnabled,
                              boolean allowRegistration, boolean defaultAdminPath) {
            this.serverName = serverName;
            this.version = version;
            this.motd = motd;
            this.onlinePlayers = onlinePlayers;
            this.maxPlayers = maxPlayers;
            this.playerNames = playerNames;
            this.whitelistMode = whitelistMode;
            this.shopEnabled = shopEnabled;
            this.signInEnabled = signInEnabled;
            this.couponEnabled = couponEnabled;
            this.leaderboardEnabled = leaderboardEnabled;
            this.allowRegistration = allowRegistration;
            this.defaultAdminPath = defaultAdminPath;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("serverName", serverName);
            obj.put("version", version);
            obj.put("motd", motd);
            obj.put("onlinePlayers", onlinePlayers);
            obj.put("maxPlayers", maxPlayers);
            obj.put("players", new JSONArray(playerNames));
            obj.put("whitelistMode", whitelistMode);
            obj.put("shopEnabled", shopEnabled);
            obj.put("signInEnabled", signInEnabled);
            obj.put("couponEnabled", couponEnabled);
            obj.put("leaderboardEnabled", leaderboardEnabled);
            obj.put("allowRegistration", allowRegistration);
            obj.put("defaultAdminPath", defaultAdminPath);
            return obj;
        }
    }

    public static final class OverviewStats {
        public final int totalUsers;
        public final int activeUsers;
        public final int inactiveUsers;
        public final int bannedUsers;
        public final int shopItemsCount;
        public final int couponsCount;
        public final int pendingDeliveriesCount;

        public OverviewStats(int totalUsers, int activeUsers, int inactiveUsers, int bannedUsers,
                             int shopItemsCount, int couponsCount, int pendingDeliveriesCount) {
            this.totalUsers = totalUsers;
            this.activeUsers = activeUsers;
            this.inactiveUsers = inactiveUsers;
            this.bannedUsers = bannedUsers;
            this.shopItemsCount = shopItemsCount;
            this.couponsCount = couponsCount;
            this.pendingDeliveriesCount = pendingDeliveriesCount;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            obj.put("totalUsers", totalUsers);
            obj.put("activeUsers", activeUsers);
            obj.put("inactiveUsers", inactiveUsers);
            obj.put("bannedUsers", bannedUsers);
            obj.put("shopItemsCount", shopItemsCount);
            obj.put("couponsCount", couponsCount);
            obj.put("pendingDeliveriesCount", pendingDeliveriesCount);
            return obj;
        }
    }
}

package com.gbc.server.storage;

import com.gbc.server.model.Models;
import com.gbc.server.service.PasswordUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * 零依赖分文件 JSON 存储后端（默认推荐）：
 * - 数据按变更频次拆分为 5 个文件：users.json / shop_items.json / coupons.json / pending_deliveries.json / admin.json；
 * - 单锁串行化 + 关键写操作同步原子落盘（tmp -> fsync -> bak -> atomic rename），写盘失败自动回滚内存；
 * - 启动时若主文件损坏自动回退 .bak 恢复；
 * - 高频在线时长统计（addOnlineTime）走内存脏标记，随定时 flush() 与停服 close() 批量落盘。
 */
public final class JsonRepository implements GbcRepository {
    private static final int SCHEMA_VERSION = 1;
    private static final String FILE_USERS = "users.json";
    private static final String FILE_SHOP = "shop_items.json";
    private static final String FILE_COUPONS = "coupons.json";
    private static final String FILE_DELIVERIES = "pending_deliveries.json";
    private static final String FILE_ADMIN = "admin.json";

    private final Path dataDir;
    private final Logger logger;
    private final Object lock = new Object();
    private volatile boolean closed = false;

    private long nextUserId = 1L;
    private long nextDeliveryId = 1L;
    private boolean usersDirty = false;

    private final Map<Long, MutableUser> usersById = new LinkedHashMap<>();
    private final Map<String, MutableUser> usersByNameKey = new HashMap<>();
    private final Map<String, MutableShopItem> shopItemsById = new LinkedHashMap<>();
    private final Map<String, MutableCoupon> couponsByCodeKey = new LinkedHashMap<>();
    private final Map<Long, MutableDelivery> deliveriesById = new LinkedHashMap<>();
    private final Map<String, MutableAdmin> adminsByUsername = new LinkedHashMap<>();

    private static final class MutableUser {
        long id;
        String name;
        String nameKey;
        String uuid;
        String passwordHash;
        String status;
        String joinDate;
        long onlineTimeMs;
        String lastLogin;
        long authorizedUntil;
        long createdAt;
        long updatedAt;
        int totalDays;
        int consecutiveDays;
        String lastSign;
        int points;
        long signUpdatedAt;
        final TreeMap<String, Long> signHistory = new TreeMap<>(Collections.reverseOrder());

        Models.UserProfile toProfile() {
            return new Models.UserProfile(
                    id, name, uuid, status, joinDate, onlineTimeMs, lastLogin, authorizedUntil,
                    totalDays, consecutiveDays, lastSign, points,
                    passwordHash != null && !passwordHash.isEmpty()
            );
        }
    }

    private static final class MutableShopItem {
        String id;
        String name;
        String itemId;
        int amount;
        int points;
        Integer stock;
        String description;
        String createdAt;
        String updatedAt;

        Models.ShopItem toModel() {
            return new Models.ShopItem(id, name, itemId, amount, points, stock, description, createdAt);
        }
    }

    private static final class MutableCouponUsage {
        String usernameKey;
        String username;
        long usedAt;

        MutableCouponUsage(String usernameKey, String username, long usedAt) {
            this.usernameKey = usernameKey;
            this.username = username;
            this.usedAt = usedAt;
        }
    }

    private static final class MutableCoupon {
        String code;
        String type;
        String designatedPlayer;
        String expiresAt;
        boolean oneTimeUse;
        boolean used;
        String createdAt;
        long updatedAt;
        final List<Models.CouponReward> items = new ArrayList<>();
        final Map<String, MutableCouponUsage> usages = new LinkedHashMap<>();

        Models.CouponRecord toModel() {
            return new Models.CouponRecord(
                    code, type, designatedPlayer, expiresAt, oneTimeUse, used, createdAt,
                    new ArrayList<>(items));
        }
    }

    private static final class MutableDelivery {
        long id;
        String playerNameKey;
        String playerName;
        String sourceLabel;
        final List<Models.CouponReward> items = new ArrayList<>();
        long createdAt;

        Models.PendingDelivery toModel() {
            return new Models.PendingDelivery(
                    id, playerName, sourceLabel, new ArrayList<>(items), createdAt);
        }
    }

    private static final class MutableAdmin {
        String username;
        String passwordHash;
        long updatedAt;

        MutableAdmin(String username, String passwordHash, long updatedAt) {
            this.username = username;
            this.passwordHash = passwordHash;
            this.updatedAt = updatedAt;
        }
    }

    public JsonRepository(File dataDir, Logger logger) throws SQLException {
        this(dataDir.toPath(), logger);
    }

    public JsonRepository(Path dataDir, Logger logger) throws SQLException {
        this.dataDir = dataDir;
        this.logger = logger;
        synchronized (lock) {
            try {
                Files.createDirectories(dataDir);
            } catch (IOException ex) {
                throw new SQLException("无法创建 JSON 数据目录: " + dataDir.toAbsolutePath(), ex);
            }
            loadAllLocked();
        }
    }

    public static boolean hasExistingData(File dataDir) {
        if (dataDir == null || !dataDir.isDirectory()) {
            return false;
        }
        String[] names = new String[] { FILE_USERS, FILE_SHOP, FILE_COUPONS, FILE_DELIVERIES, FILE_ADMIN };
        for (String name : names) {
            File f = new File(dataDir, name);
            if (f.isFile() && f.length() > 0) {
                return true;
            }
            File bak = new File(dataDir, name + ".bak");
            if (bak.isFile() && bak.length() > 0) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String getBackendName() {
        return "json";
    }

    @Override
    public String getStorageLocation() {
        return dataDir.toAbsolutePath().toString();
    }

    // ==================== 玩家账户与白名单 ====================

    @Override
    public Models.UserProfile ensurePlayerExists(String trimmedName, String nameKey, String uuidStr,
                                                 boolean hasRealUuid, String fallbackOfflineUuid,
                                                 long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser existing = usersByNameKey.get(nameKey);
            if (existing != null) {
                String prevName = existing.name;
                String prevUuid = existing.uuid;
                String prevLogin = existing.lastLogin;
                long prevUpdated = existing.updatedAt;
                existing.name = trimmedName;
                if (hasRealUuid && !uuidStr.equalsIgnoreCase(existing.uuid) && !uuidExistsForOtherLocked(uuidStr, existing.id)) {
                    existing.uuid = uuidStr;
                }
                existing.lastLogin = nowIso;
                existing.updatedAt = now;
                try {
                    saveUsersLocked();
                } catch (SQLException ex) {
                    existing.name = prevName;
                    existing.uuid = prevUuid;
                    existing.lastLogin = prevLogin;
                    existing.updatedAt = prevUpdated;
                    throw ex;
                }
                return existing.toProfile();
            }
            String safeUuid = uuidExistsForOtherLocked(uuidStr, -1L) ? fallbackOfflineUuid : uuidStr;
            long prevNextId = nextUserId;
            MutableUser created = createUserLocked(trimmedName, nameKey, safeUuid, "", "active", nowIso, now);
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                usersById.remove(created.id);
                usersByNameKey.remove(nameKey);
                nextUserId = prevNextId;
                throw ex;
            }
            return created.toProfile();
        }
    }

    @Override
    public Models.UserProfile registerPlayer(String trimmedName, String nameKey, String offlineUuid,
                                             String passwordHash, String safeStatus,
                                             long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser existing = usersByNameKey.get(nameKey);
            if (existing != null) {
                if (existing.passwordHash != null && !existing.passwordHash.isEmpty()) {
                    throw new IllegalStateException("该游戏账号已注册");
                }
                throw new IllegalStateException("该游戏账号已存在白名单记录，请在游戏内执行 /gbc passwd <密码> 设置网页密码，或联系管理员处理");
            }
            long prevNextId = nextUserId;
            MutableUser created = createUserLocked(trimmedName, nameKey, offlineUuid, passwordHash, safeStatus, nowIso, now);
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                usersById.remove(created.id);
                usersByNameKey.remove(nameKey);
                nextUserId = prevNextId;
                throw ex;
            }
            return created.toProfile();
        }
    }

    @Override
    public AuthSnapshot findPlayerAuthSnapshot(String nameKey) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersByNameKey.get(nameKey);
            if (u == null) {
                return new AuthSnapshot(-1L, null, null);
            }
            return new AuthSnapshot(u.id, u.passwordHash, u.status);
        }
    }

    @Override
    public Models.UserProfile commitWebLogin(long userId, long authUntil, long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersById.get(userId);
            if (u == null) {
                return null;
            }
            if ("banned".equals(u.status)) {
                throw new IllegalStateException("该账号已被封禁");
            }
            if (!"active".equals(u.status)) {
                throw new IllegalStateException("该账号尚未激活，请联系管理员");
            }
            long prevAuth = u.authorizedUntil;
            String prevLogin = u.lastLogin;
            long prevUpdated = u.updatedAt;
            u.authorizedUntil = authUntil;
            u.lastLogin = nowIso;
            u.updatedAt = now;
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                u.authorizedUntil = prevAuth;
                u.lastLogin = prevLogin;
                u.updatedAt = prevUpdated;
                throw ex;
            }
            return u.toProfile();
        }
    }

    @Override
    public void setPlayerPassword(String trimmedName, String nameKey, String offlineUuid,
                                  String hash, long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser existing = usersByNameKey.get(nameKey);
            if (existing == null) {
                long prevNextId = nextUserId;
                MutableUser created = createUserLocked(trimmedName, nameKey, offlineUuid, hash, "active", nowIso, now);
                try {
                    saveUsersLocked();
                } catch (SQLException ex) {
                    usersById.remove(created.id);
                    usersByNameKey.remove(nameKey);
                    nextUserId = prevNextId;
                    throw ex;
                }
            } else {
                String prevHash = existing.passwordHash;
                long prevAuth = existing.authorizedUntil;
                long prevUpdated = existing.updatedAt;
                existing.passwordHash = hash;
                existing.authorizedUntil = 0L;
                existing.updatedAt = now;
                try {
                    saveUsersLocked();
                } catch (SQLException ex) {
                    existing.passwordHash = prevHash;
                    existing.authorizedUntil = prevAuth;
                    existing.updatedAt = prevUpdated;
                    throw ex;
                }
            }
        }
    }

    @Override
    public void clearPlayerWebAuth(String nameKey, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersByNameKey.get(nameKey);
            if (u == null) {
                return;
            }
            long prevAuth = u.authorizedUntil;
            long prevUpdated = u.updatedAt;
            u.authorizedUntil = 0L;
            u.updatedAt = now;
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                u.authorizedUntil = prevAuth;
                u.updatedAt = prevUpdated;
                throw ex;
            }
        }
    }

    @Override
    public boolean updatePlayerPasswordCas(long userId, String expectedOldHash, String nextHash, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersById.get(userId);
            if (u == null || !equalsNullable(u.passwordHash, expectedOldHash)) {
                return false;
            }
            String prevHash = u.passwordHash;
            long prevAuth = u.authorizedUntil;
            long prevUpdated = u.updatedAt;
            u.passwordHash = nextHash;
            u.authorizedUntil = 0L;
            u.updatedAt = now;
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                u.passwordHash = prevHash;
                u.authorizedUntil = prevAuth;
                u.updatedAt = prevUpdated;
                throw ex;
            }
            return true;
        }
    }

    @Override
    public Models.UserProfile getUserByNameKey(String nameKey) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersByNameKey.get(nameKey);
            return u == null ? null : u.toProfile();
        }
    }

    @Override
    public int countUsers() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            return usersById.size();
        }
    }

    @Override
    public List<Models.UserProfile> listUsersPage(int limit, int offset) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<MutableUser> all = new ArrayList<>(usersById.values());
            Collections.sort(all, new Comparator<MutableUser>() {
                @Override
                public int compare(MutableUser a, MutableUser b) {
                    return Long.compare(b.id, a.id);
                }
            });
            List<Models.UserProfile> result = new ArrayList<>();
            int end = Math.min(all.size(), offset + limit);
            for (int i = offset; i < end; i++) {
                result.add(all.get(i).toProfile());
            }
            return result;
        }
    }

    @Override
    public int countUsersFiltered(String query, String status) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            String st = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
            int count = 0;
            for (MutableUser u : usersById.values()) {
                if (matchesUserFilter(u, q, st)) {
                    count++;
                }
            }
            return count;
        }
    }

    @Override
    public List<Models.UserProfile> listUsersFiltered(String query, String status, int limit, int offset) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            String st = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
            List<MutableUser> matched = new ArrayList<>();
            for (MutableUser u : usersById.values()) {
                if (matchesUserFilter(u, q, st)) {
                    matched.add(u);
                }
            }
            Collections.sort(matched, new Comparator<MutableUser>() {
                @Override
                public int compare(MutableUser a, MutableUser b) {
                    return Long.compare(b.id, a.id);
                }
            });
            List<Models.UserProfile> result = new ArrayList<>();
            int end = Math.min(matched.size(), offset + limit);
            for (int i = offset; i < end; i++) {
                result.add(matched.get(i).toProfile());
            }
            return result;
        }
    }

    private static boolean matchesUserFilter(MutableUser u, String q, String st) {
        if (!st.isEmpty() && !"all".equals(st) && !st.equalsIgnoreCase(u.status)) {
            return false;
        }
        if (!q.isEmpty()) {
            String name = u.name == null ? "" : u.name.toLowerCase(Locale.ROOT);
            String uuid = u.uuid == null ? "" : u.uuid.toLowerCase(Locale.ROOT);
            if (!name.contains(q) && !uuid.contains(q)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Models.OverviewStats getOverviewStats() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            int total = usersById.size();
            int active = 0;
            int inactive = 0;
            int banned = 0;
            for (MutableUser u : usersById.values()) {
                if ("active".equalsIgnoreCase(u.status)) {
                    active++;
                } else if ("banned".equalsIgnoreCase(u.status)) {
                    banned++;
                } else {
                    inactive++;
                }
            }
            return new Models.OverviewStats(
                    total,
                    active,
                    inactive,
                    banned,
                    shopItemsById.size(),
                    couponsByCodeKey.size(),
                    deliveriesById.size()
            );
        }
    }

    @Override
    public boolean updateUserStatus(String trimmedName, String nameKey, String offlineUuid,
                                    String safeStatus, boolean canAutoCreateActive,
                                    long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser existing = usersByNameKey.get(nameKey);
            if (existing == null) {
                if (canAutoCreateActive) {
                    long prevNextId = nextUserId;
                    MutableUser created = createUserLocked(trimmedName, nameKey, offlineUuid, "", "active", nowIso, now);
                    try {
                        saveUsersLocked();
                    } catch (SQLException ex) {
                        usersById.remove(created.id);
                        usersByNameKey.remove(nameKey);
                        nextUserId = prevNextId;
                        throw ex;
                    }
                    return true;
                }
                return false;
            }
            String prevStatus = existing.status;
            long prevUpdated = existing.updatedAt;
            existing.status = safeStatus;
            existing.updatedAt = now;
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                existing.status = prevStatus;
                existing.updatedAt = prevUpdated;
                throw ex;
            }
            return true;
        }
    }

    @Override
    public boolean deleteUser(String nameKey) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser removed = usersByNameKey.remove(nameKey);
            if (removed == null) {
                return false;
            }
            usersById.remove(removed.id);
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                usersById.put(removed.id, removed);
                usersByNameKey.put(nameKey, removed);
                throw ex;
            }
            return true;
        }
    }

    @Override
    public Models.UserProfile adjustPoints(String nameKey, int delta, boolean absolute, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser existing = usersByNameKey.get(nameKey);
            if (existing == null) {
                return null;
            }
            int prevPoints = existing.points;
            long prevSignUpdated = existing.signUpdatedAt;
            long computed = absolute ? (long) delta : ((long) existing.points + (long) delta);
            existing.points = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, computed));
            existing.signUpdatedAt = now;
            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                existing.points = prevPoints;
                existing.signUpdatedAt = prevSignUpdated;
                throw ex;
            }
            return existing.toProfile();
        }
    }

    // ==================== 每日签到 ====================

    @Override
    public Models.SignInResult signIn(String trimmedName, String nameKey, String offlineUuid, boolean validUsername,
                                      String todayStr, String yesterdayStr,
                                      int basePoints, int streakBonusPerDay, int maxStreakBonus,
                                      long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser user = usersByNameKey.get(nameKey);
            boolean newlyCreated = false;
            long prevNextId = nextUserId;
            if (user == null) {
                if (!validUsername) {
                    return new Models.SignInResult(false, "玩家账户不存在。", 0, 0, 0, 0, todayStr);
                }
                user = createUserLocked(trimmedName, nameKey, offlineUuid, "", "active", nowIso, now);
                newlyCreated = true;
            }
            if ("banned".equals(user.status)) {
                return new Models.SignInResult(false, "账号已被封禁，无法签到。", 0, user.points, user.totalDays, user.consecutiveDays, todayStr);
            }
            if (todayStr.equals(user.lastSign)) {
                return new Models.SignInResult(false, "今日已签到，明天再来吧！", 0, user.points, user.totalDays, user.consecutiveDays, todayStr);
            }

            int prevTotal = user.totalDays;
            int prevConsecutive = user.consecutiveDays;
            String prevLastSign = user.lastSign;
            int prevPoints = user.points;
            long prevSignUpdated = user.signUpdatedAt;
            Long prevHistVal = user.signHistory.get(todayStr);

            int nextConsecutive = yesterdayStr.equals(user.lastSign) ? (user.consecutiveDays + 1) : 1;
            int nextTotal = user.totalDays + 1;
            long rawBonus = Math.max(0L, (long) (nextConsecutive - 1)) * (long) streakBonusPerDay;
            int bonus = (int) Math.min((long) maxStreakBonus, rawBonus);
            int earned = (int) Math.min(Integer.MAX_VALUE, (long) basePoints + (long) bonus);
            int nextPoints = (int) Math.min(Integer.MAX_VALUE, (long) user.points + (long) earned);

            user.totalDays = nextTotal;
            user.consecutiveDays = nextConsecutive;
            user.lastSign = todayStr;
            user.points = nextPoints;
            user.signUpdatedAt = now;
            if (prevHistVal == null) {
                user.signHistory.put(todayStr, now);
            }

            try {
                saveUsersLocked();
            } catch (SQLException ex) {
                if (newlyCreated) {
                    usersById.remove(user.id);
                    usersByNameKey.remove(nameKey);
                    nextUserId = prevNextId;
                } else {
                    user.totalDays = prevTotal;
                    user.consecutiveDays = prevConsecutive;
                    user.lastSign = prevLastSign;
                    user.points = prevPoints;
                    user.signUpdatedAt = prevSignUpdated;
                    if (prevHistVal == null) {
                        user.signHistory.remove(todayStr);
                    }
                }
                throw ex;
            }
            return new Models.SignInResult(true,
                    "签到成功！获得 " + earned + " 积分（连续 " + nextConsecutive + " 天）",
                    earned, nextPoints, nextTotal, nextConsecutive, todayStr);
        }
    }

    @Override
    public List<String> getSignHistory(String nameKey, int limit) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser user = usersByNameKey.get(nameKey);
            if (user == null) {
                return Collections.emptyList();
            }
            List<String> dates = new ArrayList<>();
            for (String date : user.signHistory.keySet()) {
                dates.add(date);
                if (dates.size() >= limit) {
                    break;
                }
            }
            return dates;
        }
    }

    // ==================== 积分商城 ====================

    @Override
    public List<Models.ShopItem> listShopItems() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<MutableShopItem> all = new ArrayList<>(shopItemsById.values());
            Collections.sort(all, new Comparator<MutableShopItem>() {
                @Override
                public int compare(MutableShopItem a, MutableShopItem b) {
                    return b.createdAt.compareTo(a.createdAt);
                }
            });
            List<Models.ShopItem> out = new ArrayList<>(all.size());
            for (MutableShopItem item : all) {
                out.add(item.toModel());
            }
            return out;
        }
    }

    @Override
    public Models.ShopItem addShopItem(String id, String name, String itemId, int amount,
                                       int points, Integer stock, String description,
                                       String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            if (shopItemsById.containsKey(id)) {
                throw new SQLException("商品 ID 已存在: " + id);
            }
            MutableShopItem item = new MutableShopItem();
            item.id = id;
            item.name = name;
            item.itemId = itemId;
            item.amount = amount;
            item.points = points;
            item.stock = stock;
            item.description = description == null ? "" : description;
            item.createdAt = nowIso;
            item.updatedAt = nowIso;
            shopItemsById.put(id, item);
            try {
                saveShopItemsLocked();
            } catch (SQLException ex) {
                shopItemsById.remove(id);
                throw ex;
            }
            return item.toModel();
        }
    }

    @Override
    public Models.ShopItem updateShopItem(String id, String name, String itemId, int amount,
                                          int points, Integer stock, String description,
                                          String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableShopItem existing = shopItemsById.get(id);
            if (existing == null) {
                return null;
            }
            String oldName = existing.name;
            String oldItemId = existing.itemId;
            int oldAmount = existing.amount;
            int oldPoints = existing.points;
            Integer oldStock = existing.stock;
            String oldDesc = existing.description;
            String oldUpdatedAt = existing.updatedAt;

            existing.name = name;
            existing.itemId = itemId;
            existing.amount = amount;
            existing.points = points;
            existing.stock = stock;
            existing.description = description == null ? "" : description;
            existing.updatedAt = nowIso;
            try {
                saveShopItemsLocked();
            } catch (SQLException ex) {
                existing.name = oldName;
                existing.itemId = oldItemId;
                existing.amount = oldAmount;
                existing.points = oldPoints;
                existing.stock = oldStock;
                existing.description = oldDesc;
                existing.updatedAt = oldUpdatedAt;
                throw ex;
            }
            return existing.toModel();
        }
    }

    @Override
    public boolean deleteShopItem(String itemIdKey) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableShopItem removed = shopItemsById.remove(itemIdKey);
            if (removed == null) {
                return false;
            }
            try {
                saveShopItemsLocked();
            } catch (SQLException ex) {
                shopItemsById.put(itemIdKey, removed);
                throw ex;
            }
            return true;
        }
    }

    @Override
    public Models.PurchaseResult purchaseShopItem(String nameKey, String shopItemId,
                                                  long now, String nowIso) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser user = usersByNameKey.get(nameKey);
            if (user == null) {
                return new Models.PurchaseResult(false, "玩家账户不存在。", 0, -1, null);
            }
            if ("banned".equals(user.status)) {
                return new Models.PurchaseResult(false, "账号已被封禁，无法购买。", user.points, -1, null);
            }
            MutableShopItem item = shopItemsById.get(shopItemId);
            if (item == null) {
                return new Models.PurchaseResult(false, "商品不存在或已下架。", user.points, -1, null);
            }
            if (item.stock != null && item.stock <= 0) {
                return new Models.PurchaseResult(false, "该商品已售罄。", user.points, -1, null);
            }
            if (user.points < item.points) {
                return new Models.PurchaseResult(false, "积分不足（需要 " + item.points + "，当前 " + user.points + "）。",
                        user.points, -1, null);
            }

            Integer prevStock = item.stock;
            String prevItemUpdated = item.updatedAt;
            int prevPoints = user.points;
            long prevSignUpdated = user.signUpdatedAt;
            long prevNextDeliveryId = nextDeliveryId;

            if (item.stock != null) {
                item.stock = item.stock - 1;
                item.updatedAt = nowIso;
            }
            int remaining = user.points - item.points;
            user.points = remaining;
            user.signUpdatedAt = now;

            List<Models.CouponReward> rewards = Collections.singletonList(new Models.CouponReward(item.itemId, item.amount));
            MutableDelivery delivery = enqueueDeliveryLocked(nameKey, user.name, "商城购买: " + item.name, rewards, now);

            try {
                if (prevStock != null) {
                    saveShopItemsLocked();
                }
                saveUsersLocked();
                saveDeliveriesLocked();
            } catch (SQLException ex) {
                item.stock = prevStock;
                item.updatedAt = prevItemUpdated;
                user.points = prevPoints;
                user.signUpdatedAt = prevSignUpdated;
                deliveriesById.remove(delivery.id);
                nextDeliveryId = prevNextDeliveryId;
                // 尽力把已改的文件恢复一致
                try {
                    if (prevStock != null) {
                        saveShopItemsLocked();
                    }
                    saveUsersLocked();
                } catch (SQLException ignored) {
                }
                throw ex;
            }
            return new Models.PurchaseResult(true, "购买成功！物品将立即发放到你的背包（离线则下次进服自动领取）。",
                    remaining, delivery.id, rewards);
        }
    }

    // ==================== 兑换码系统 ====================

    @Override
    public Models.CouponRecord createCoupon(String code, String type, String designatedPlayer,
                                            String expiresIso, boolean oneTimeUse, String createdIso,
                                            long now, List<Models.CouponReward> rewards) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            String codeKey = code.toLowerCase(Locale.ROOT);
            if (couponsByCodeKey.containsKey(codeKey)) {
                throw new SQLException("兑换码已存在: " + code);
            }
            MutableCoupon c = new MutableCoupon();
            c.code = code;
            c.type = type;
            c.designatedPlayer = designatedPlayer;
            c.expiresAt = expiresIso;
            c.oneTimeUse = oneTimeUse;
            c.used = false;
            c.createdAt = createdIso;
            c.updatedAt = now;
            for (Models.CouponReward r : rewards) {
                c.items.add(new Models.CouponReward(r.itemId.trim().toLowerCase(Locale.ROOT), r.amount));
            }
            couponsByCodeKey.put(codeKey, c);
            try {
                saveCouponsLocked();
            } catch (SQLException ex) {
                couponsByCodeKey.remove(codeKey);
                throw ex;
            }
            return c.toModel();
        }
    }

    @Override
    public int countCoupons() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            return couponsByCodeKey.size();
        }
    }

    @Override
    public List<Models.CouponRecord> listCouponsPage(int limit, int offset) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<MutableCoupon> all = new ArrayList<>(couponsByCodeKey.values());
            Collections.sort(all, new Comparator<MutableCoupon>() {
                @Override
                public int compare(MutableCoupon a, MutableCoupon b) {
                    return Long.compare(b.updatedAt, a.updatedAt);
                }
            });
            List<Models.CouponRecord> out = new ArrayList<>();
            int end = Math.min(all.size(), offset + limit);
            for (int i = offset; i < end; i++) {
                out.add(all.get(i).toModel());
            }
            return out;
        }
    }

    @Override
    public boolean deleteCoupon(String code) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            if (code == null) {
                return false;
            }
            String key = code.toLowerCase(Locale.ROOT);
            MutableCoupon removed = couponsByCodeKey.remove(key);
            if (removed == null) {
                return false;
            }
            try {
                saveCouponsLocked();
            } catch (SQLException ex) {
                couponsByCodeKey.put(key, removed);
                throw ex;
            }
            return true;
        }
    }

    @Override
    public Models.RedeemResult redeemCoupon(String trimmedUsername, String nameKey, String code, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser user = usersByNameKey.get(nameKey);
            if (user != null && "banned".equals(user.status)) {
                return new Models.RedeemResult(false, "账号已被封禁，无法使用兑换码。", -1, null);
            }
            MutableCoupon c = couponsByCodeKey.get(code.toLowerCase(Locale.ROOT));
            if (c == null) {
                return new Models.RedeemResult(false, "兑换码不存在或已失效。", -1, null);
            }
            if (c.oneTimeUse && c.used) {
                return new Models.RedeemResult(false, "该兑换码已被使用。", -1, null);
            }
            try {
                Instant exp = Instant.parse(c.expiresAt);
                if (exp.toEpochMilli() <= now) {
                    return new Models.RedeemResult(false, "该兑换码已过期。", -1, null);
                }
            } catch (Exception ex) {
                return new Models.RedeemResult(false, "兑换码有效期配置异常，无法使用。", -1, null);
            }
            if (c.designatedPlayer != null && !c.designatedPlayer.trim().isEmpty()
                    && !PasswordUtil.normalizeNameKey(c.designatedPlayer).equals(nameKey)) {
                return new Models.RedeemResult(false, "该兑换码仅限指定玩家 " + c.designatedPlayer + " 使用。", -1, null);
            }
            if (c.usages.containsKey(nameKey)) {
                return new Models.RedeemResult(false, "你已经领取过该兑换码。", -1, null);
            }
            if (c.items.isEmpty()) {
                return new Models.RedeemResult(false, "兑换码奖励配置为空。", -1, null);
            }

            boolean prevUsed = c.used;
            long prevUpdated = c.updatedAt;
            long prevNextDeliveryId = nextDeliveryId;

            c.usages.put(nameKey, new MutableCouponUsage(nameKey, trimmedUsername, now));
            if (c.oneTimeUse) {
                c.used = true;
                c.updatedAt = now;
            }
            List<Models.CouponReward> rewards = new ArrayList<>(c.items);
            MutableDelivery delivery = enqueueDeliveryLocked(nameKey, trimmedUsername, "兑换码: " + c.code, rewards, now);

            try {
                saveCouponsLocked();
                saveDeliveriesLocked();
            } catch (SQLException ex) {
                c.usages.remove(nameKey);
                c.used = prevUsed;
                c.updatedAt = prevUpdated;
                deliveriesById.remove(delivery.id);
                nextDeliveryId = prevNextDeliveryId;
                try {
                    saveCouponsLocked();
                } catch (SQLException ignored) {
                }
                throw ex;
            }
            return new Models.RedeemResult(true, "兑换成功！", delivery.id, rewards);
        }
    }

    // ==================== 待发货防丢账本 ====================

    @Override
    public List<Models.PendingDelivery> getPendingDeliveries(String nameKey) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<MutableDelivery> matched = new ArrayList<>();
            for (MutableDelivery d : deliveriesById.values()) {
                if (nameKey.equals(d.playerNameKey)) {
                    matched.add(d);
                }
            }
            Collections.sort(matched, new Comparator<MutableDelivery>() {
                @Override
                public int compare(MutableDelivery a, MutableDelivery b) {
                    return Long.compare(a.id, b.id);
                }
            });
            List<Models.PendingDelivery> out = new ArrayList<>(matched.size());
            for (MutableDelivery d : matched) {
                out.add(d.toModel());
            }
            return out;
        }
    }

    @Override
    public boolean completePendingDelivery(long deliveryId) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableDelivery removed = deliveriesById.remove(deliveryId);
            if (removed == null) {
                return false;
            }
            try {
                saveDeliveriesLocked();
            } catch (SQLException ex) {
                deliveriesById.put(deliveryId, removed);
                throw ex;
            }
            return true;
        }
    }

    // ==================== 在线时长与排行榜 ====================

    @Override
    public void addOnlineTime(String nameKey, long deltaMs, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableUser u = usersByNameKey.get(nameKey);
            if (u == null) {
                return;
            }
            u.onlineTimeMs += deltaMs;
            u.updatedAt = now;
            usersDirty = true;
        }
    }

    @Override
    public List<Models.LeaderboardEntry> getLeaderboard(final boolean byTime, int limit) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<MutableUser> eligible = new ArrayList<>();
            for (MutableUser u : usersById.values()) {
                if (!"banned".equals(u.status)) {
                    eligible.add(u);
                }
            }
            Collections.sort(eligible, new Comparator<MutableUser>() {
                @Override
                public int compare(MutableUser a, MutableUser b) {
                    if (byTime) {
                        int cmp = Long.compare(b.onlineTimeMs, a.onlineTimeMs);
                        if (cmp != 0) {
                            return cmp;
                        }
                        return Integer.compare(b.points, a.points);
                    }
                    int cmp = Integer.compare(b.points, a.points);
                    if (cmp != 0) {
                        return cmp;
                    }
                    return Long.compare(b.onlineTimeMs, a.onlineTimeMs);
                }
            });
            int n = Math.min(limit, eligible.size());
            List<Models.LeaderboardEntry> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                MutableUser u = eligible.get(i);
                out.add(new Models.LeaderboardEntry(i + 1, u.name, u.points, u.totalDays, u.onlineTimeMs));
            }
            return out;
        }
    }

    // ==================== Web 管理员账户 ====================

    @Override
    public boolean hasAdminUser() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            return !adminsByUsername.isEmpty();
        }
    }

    @Override
    public void setAdminAccount(String username, String passwordHash, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            Map<String, MutableAdmin> backup = new LinkedHashMap<>(adminsByUsername);
            adminsByUsername.clear();
            adminsByUsername.put(username, new MutableAdmin(username, passwordHash, now));
            try {
                saveAdminsLocked();
            } catch (SQLException ex) {
                adminsByUsername.clear();
                adminsByUsername.putAll(backup);
                throw ex;
            }
        }
    }

    @Override
    public String findAdminPasswordHash(String username) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableAdmin a = adminsByUsername.get(username);
            return a == null ? null : a.passwordHash;
        }
    }

    @Override
    public boolean updateAdminPasswordCas(String username, String expectedOldHash, String nextHash, long now) throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            MutableAdmin a = adminsByUsername.get(username);
            if (a == null || !equalsNullable(a.passwordHash, expectedOldHash)) {
                return false;
            }
            String prevHash = a.passwordHash;
            long prevUpdated = a.updatedAt;
            a.passwordHash = nextHash;
            a.updatedAt = now;
            try {
                saveAdminsLocked();
            } catch (SQLException ex) {
                a.passwordHash = prevHash;
                a.updatedAt = prevUpdated;
                throw ex;
            }
            return true;
        }
    }

    // ==================== 迁移与生命周期 ====================

    @Override
    public StorageSnapshot exportSnapshot() throws SQLException {
        synchronized (lock) {
            ensureOpenLocked();
            List<StorageSnapshot.UserRecord> users = new ArrayList<>(usersById.size());
            for (MutableUser u : usersById.values()) {
                List<StorageSnapshot.SignHistoryRecord> hist = new ArrayList<>(u.signHistory.size());
                for (Map.Entry<String, Long> e : u.signHistory.entrySet()) {
                    hist.add(new StorageSnapshot.SignHistoryRecord(e.getKey(), e.getValue()));
                }
                users.add(new StorageSnapshot.UserRecord(
                        u.id, u.name, u.nameKey, u.uuid, u.passwordHash, u.status, u.joinDate,
                        u.onlineTimeMs, u.lastLogin, u.authorizedUntil, u.createdAt, u.updatedAt,
                        u.totalDays, u.consecutiveDays, u.lastSign, u.points, u.signUpdatedAt, hist));
            }
            List<StorageSnapshot.ShopItemRecord> shop = new ArrayList<>(shopItemsById.size());
            for (MutableShopItem s : shopItemsById.values()) {
                shop.add(new StorageSnapshot.ShopItemRecord(
                        s.id, s.name, s.itemId, s.amount, s.points, s.stock, s.description, s.createdAt, s.updatedAt));
            }
            List<StorageSnapshot.CouponFullRecord> coupons = new ArrayList<>(couponsByCodeKey.size());
            for (MutableCoupon c : couponsByCodeKey.values()) {
                List<StorageSnapshot.CouponUsageRecord> usages = new ArrayList<>(c.usages.size());
                for (MutableCouponUsage u : c.usages.values()) {
                    usages.add(new StorageSnapshot.CouponUsageRecord(u.usernameKey, u.username, u.usedAt));
                }
                coupons.add(new StorageSnapshot.CouponFullRecord(
                        c.code, c.type, c.designatedPlayer, c.expiresAt, c.oneTimeUse, c.used,
                        c.createdAt, c.updatedAt, new ArrayList<>(c.items), usages));
            }
            List<StorageSnapshot.PendingDeliveryRecord> deliveries = new ArrayList<>(deliveriesById.size());
            for (MutableDelivery d : deliveriesById.values()) {
                deliveries.add(new StorageSnapshot.PendingDeliveryRecord(
                        d.id, d.playerNameKey, d.playerName, d.sourceLabel, new ArrayList<>(d.items), d.createdAt));
            }
            List<StorageSnapshot.AdminUserRecord> admins = new ArrayList<>(adminsByUsername.size());
            for (MutableAdmin a : adminsByUsername.values()) {
                admins.add(new StorageSnapshot.AdminUserRecord(a.username, a.passwordHash, a.updatedAt));
            }
            return new StorageSnapshot(users, shop, coupons, deliveries, admins);
        }
    }

    @Override
    public void importSnapshot(StorageSnapshot snapshot) throws SQLException {
        if (snapshot == null) {
            return;
        }
        synchronized (lock) {
            ensureOpenLocked();
            usersById.clear();
            usersByNameKey.clear();
            long maxUserId = 0L;
            for (StorageSnapshot.UserRecord r : snapshot.users) {
                MutableUser u = new MutableUser();
                u.id = r.id;
                u.name = r.name;
                u.nameKey = r.nameKey;
                u.uuid = r.uuid;
                u.passwordHash = r.passwordHash;
                u.status = r.status;
                u.joinDate = r.joinDate;
                u.onlineTimeMs = r.onlineTimeMs;
                u.lastLogin = r.lastLogin;
                u.authorizedUntil = r.authorizedUntil;
                u.createdAt = r.createdAt;
                u.updatedAt = r.updatedAt;
                u.totalDays = r.totalDays;
                u.consecutiveDays = r.consecutiveDays;
                u.lastSign = r.lastSign;
                u.points = r.points;
                u.signUpdatedAt = r.signUpdatedAt;
                for (StorageSnapshot.SignHistoryRecord h : r.signHistory) {
                    u.signHistory.put(h.signDate, h.signedAt);
                }
                usersById.put(u.id, u);
                usersByNameKey.put(u.nameKey, u);
                if (u.id > maxUserId) {
                    maxUserId = u.id;
                }
            }
            nextUserId = maxUserId + 1L;

            shopItemsById.clear();
            for (StorageSnapshot.ShopItemRecord s : snapshot.shopItems) {
                MutableShopItem item = new MutableShopItem();
                item.id = s.id;
                item.name = s.name;
                item.itemId = s.itemId;
                item.amount = s.amount;
                item.points = s.points;
                item.stock = s.stock;
                item.description = s.description;
                item.createdAt = s.createdAt;
                item.updatedAt = s.updatedAt;
                shopItemsById.put(item.id, item);
            }

            couponsByCodeKey.clear();
            for (StorageSnapshot.CouponFullRecord c : snapshot.coupons) {
                MutableCoupon mc = new MutableCoupon();
                mc.code = c.code;
                mc.type = c.type;
                mc.designatedPlayer = c.designatedPlayer;
                mc.expiresAt = c.expiresAt;
                mc.oneTimeUse = c.oneTimeUse;
                mc.used = c.used;
                mc.createdAt = c.createdAt;
                mc.updatedAt = c.updatedAt;
                mc.items.addAll(c.items);
                for (StorageSnapshot.CouponUsageRecord u : c.usages) {
                    mc.usages.put(u.usernameKey, new MutableCouponUsage(u.usernameKey, u.username, u.usedAt));
                }
                couponsByCodeKey.put(mc.code.toLowerCase(Locale.ROOT), mc);
            }

            deliveriesById.clear();
            long maxDeliveryId = 0L;
            for (StorageSnapshot.PendingDeliveryRecord d : snapshot.pendingDeliveries) {
                MutableDelivery md = new MutableDelivery();
                md.id = d.id;
                md.playerNameKey = d.playerNameKey;
                md.playerName = d.playerName;
                md.sourceLabel = d.sourceLabel;
                md.items.addAll(d.items);
                md.createdAt = d.createdAt;
                deliveriesById.put(md.id, md);
                if (md.id > maxDeliveryId) {
                    maxDeliveryId = md.id;
                }
            }
            nextDeliveryId = maxDeliveryId + 1L;

            adminsByUsername.clear();
            for (StorageSnapshot.AdminUserRecord a : snapshot.adminUsers) {
                adminsByUsername.put(a.username, new MutableAdmin(a.username, a.passwordHash, a.updatedAt));
            }

            saveUsersLocked();
            saveShopItemsLocked();
            saveCouponsLocked();
            saveDeliveriesLocked();
            saveAdminsLocked();
        }
    }

    @Override
    public void flush() throws SQLException {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (usersDirty) {
                saveUsersLocked();
            }
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            try {
                if (usersDirty) {
                    saveUsersLocked();
                }
            } catch (SQLException ex) {
                if (logger != null) {
                    logger.warning("关闭 JSON 存储时刷盘失败: " + ex.getMessage());
                }
            } finally {
                closed = true;
            }
        }
    }

    // ==================== 内部内存与文件操作 ====================

    private void ensureOpenLocked() throws SQLException {
        if (closed) {
            throw new SQLException("数据库已关闭");
        }
    }

    private MutableUser createUserLocked(String name, String nameKey, String uuid, String passwordHash,
                                         String status, String joinDate, long now) {
        MutableUser u = new MutableUser();
        u.id = nextUserId++;
        u.name = name;
        u.nameKey = nameKey;
        u.uuid = uuid;
        u.passwordHash = passwordHash == null ? "" : passwordHash;
        u.status = status;
        u.joinDate = joinDate;
        u.onlineTimeMs = 0L;
        u.lastLogin = joinDate;
        u.authorizedUntil = 0L;
        u.createdAt = now;
        u.updatedAt = now;
        u.totalDays = 0;
        u.consecutiveDays = 0;
        u.lastSign = null;
        u.points = 0;
        u.signUpdatedAt = now;
        usersById.put(u.id, u);
        usersByNameKey.put(u.nameKey, u);
        return u;
    }

    private boolean uuidExistsForOtherLocked(String uuid, long excludeUserId) {
        for (MutableUser u : usersById.values()) {
            if (u.id != excludeUserId && uuid.equals(u.uuid)) {
                return true;
            }
        }
        return false;
    }

    private MutableDelivery enqueueDeliveryLocked(String playerNameKey, String playerName,
                                                  String sourceLabel, List<Models.CouponReward> rewards, long now) {
        MutableDelivery d = new MutableDelivery();
        d.id = nextDeliveryId++;
        d.playerNameKey = playerNameKey;
        d.playerName = playerName;
        d.sourceLabel = sourceLabel;
        d.items.addAll(rewards);
        d.createdAt = now;
        deliveriesById.put(d.id, d);
        return d;
    }

    private void loadAllLocked() throws SQLException {
        loadUsersLocked();
        loadShopItemsLocked();
        loadCouponsLocked();
        loadDeliveriesLocked();
        loadAdminsLocked();
    }

    private void loadUsersLocked() throws SQLException {
        JSONObject root = readJsonWithBackup(FILE_USERS);
        if (root == null) {
            return;
        }
        long maxId = 0L;
        JSONArray arr = root.optJSONArray("users");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                MutableUser u = new MutableUser();
                u.id = o.getLong("id");
                u.name = o.getString("name");
                u.nameKey = o.getString("nameKey");
                u.uuid = o.getString("uuid");
                u.passwordHash = o.optString("passwordHash", "");
                u.status = o.optString("status", "active");
                u.joinDate = o.optString("joinDate", "");
                u.onlineTimeMs = Math.max(0L, o.optLong("onlineTimeMs", 0L));
                u.lastLogin = optNullableString(o, "lastLogin");
                u.authorizedUntil = o.optLong("authorizedUntil", 0L);
                u.createdAt = o.optLong("createdAt", 0L);
                u.updatedAt = o.optLong("updatedAt", 0L);
                JSONObject sign = o.optJSONObject("sign");
                if (sign != null) {
                    u.totalDays = Math.max(0, sign.optInt("totalDays", 0));
                    u.consecutiveDays = Math.max(0, sign.optInt("consecutiveDays", 0));
                    u.lastSign = optNullableString(sign, "lastSign");
                    u.points = Math.max(0, sign.optInt("points", 0));
                    u.signUpdatedAt = sign.optLong("updatedAt", u.updatedAt);
                } else {
                    u.signUpdatedAt = u.updatedAt;
                }
                JSONArray hist = o.optJSONArray("signHistory");
                if (hist != null) {
                    for (int j = 0; j < hist.length(); j++) {
                        JSONObject h = hist.getJSONObject(j);
                        u.signHistory.put(h.getString("signDate"), h.optLong("signedAt", 0L));
                    }
                }
                usersById.put(u.id, u);
                usersByNameKey.put(u.nameKey, u);
                if (u.id > maxId) {
                    maxId = u.id;
                }
            }
        }
        nextUserId = Math.max(root.optLong("nextUserId", 1L), maxId + 1L);
    }

    private void loadShopItemsLocked() throws SQLException {
        JSONObject root = readJsonWithBackup(FILE_SHOP);
        if (root == null) {
            return;
        }
        JSONArray arr = root.optJSONArray("items");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            MutableShopItem s = new MutableShopItem();
            s.id = o.getString("id");
            s.name = o.getString("name");
            s.itemId = o.getString("itemId");
            s.amount = o.getInt("amount");
            s.points = o.getInt("points");
            s.stock = o.isNull("stock") ? null : o.getInt("stock");
            s.description = o.optString("description", "");
            s.createdAt = o.optString("createdAt", "");
            s.updatedAt = o.optString("updatedAt", s.createdAt);
            shopItemsById.put(s.id, s);
        }
    }

    private void loadCouponsLocked() throws SQLException {
        JSONObject root = readJsonWithBackup(FILE_COUPONS);
        if (root == null) {
            return;
        }
        JSONArray arr = root.optJSONArray("coupons");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            MutableCoupon c = new MutableCoupon();
            c.code = o.getString("code");
            c.type = o.optString("type", "item");
            c.designatedPlayer = optNullableString(o, "designatedPlayer");
            c.expiresAt = o.getString("expiresAt");
            c.oneTimeUse = o.optBoolean("oneTimeUse", true);
            c.used = o.optBoolean("used", false);
            c.createdAt = o.optString("createdAt", "");
            c.updatedAt = o.optLong("updatedAt", 0L);
            JSONArray items = o.optJSONArray("items");
            if (items != null) {
                for (int j = 0; j < items.length(); j++) {
                    JSONObject r = items.getJSONObject(j);
                    c.items.add(new Models.CouponReward(r.getString("itemId"), r.getInt("amount")));
                }
            }
            JSONArray usages = o.optJSONArray("usages");
            if (usages != null) {
                for (int j = 0; j < usages.length(); j++) {
                    JSONObject u = usages.getJSONObject(j);
                    String uk = u.getString("usernameKey");
                    c.usages.put(uk, new MutableCouponUsage(uk, u.optString("username", uk), u.optLong("usedAt", 0L)));
                }
            }
            couponsByCodeKey.put(c.code.toLowerCase(Locale.ROOT), c);
        }
    }

    private void loadDeliveriesLocked() throws SQLException {
        JSONObject root = readJsonWithBackup(FILE_DELIVERIES);
        if (root == null) {
            return;
        }
        long maxId = 0L;
        JSONArray arr = root.optJSONArray("deliveries");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                MutableDelivery d = new MutableDelivery();
                d.id = o.getLong("id");
                d.playerNameKey = o.getString("playerNameKey");
                d.playerName = o.getString("playerName");
                d.sourceLabel = o.optString("sourceLabel", "");
                d.createdAt = o.optLong("createdAt", 0L);
                JSONArray items = o.optJSONArray("items");
                if (items != null) {
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject r = items.getJSONObject(j);
                        d.items.add(new Models.CouponReward(r.getString("itemId"), r.getInt("amount")));
                    }
                }
                deliveriesById.put(d.id, d);
                if (d.id > maxId) {
                    maxId = d.id;
                }
            }
        }
        nextDeliveryId = Math.max(root.optLong("nextDeliveryId", 1L), maxId + 1L);
    }

    private void loadAdminsLocked() throws SQLException {
        JSONObject root = readJsonWithBackup(FILE_ADMIN);
        if (root == null) {
            return;
        }
        JSONArray arr = root.optJSONArray("admins");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String user = o.getString("username");
            adminsByUsername.put(user, new MutableAdmin(user, o.getString("passwordHash"), o.optLong("updatedAt", 0L)));
        }
    }

    private void saveUsersLocked() throws SQLException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("nextUserId", nextUserId);
        JSONArray arr = new JSONArray();
        for (MutableUser u : usersById.values()) {
            JSONObject o = new JSONObject();
            o.put("id", u.id);
            o.put("name", u.name);
            o.put("nameKey", u.nameKey);
            o.put("uuid", u.uuid);
            o.put("passwordHash", u.passwordHash);
            o.put("status", u.status);
            o.put("joinDate", u.joinDate);
            o.put("onlineTimeMs", u.onlineTimeMs);
            o.put("lastLogin", u.lastLogin == null ? JSONObject.NULL : u.lastLogin);
            o.put("authorizedUntil", u.authorizedUntil);
            o.put("createdAt", u.createdAt);
            o.put("updatedAt", u.updatedAt);

            JSONObject sign = new JSONObject();
            sign.put("totalDays", u.totalDays);
            sign.put("consecutiveDays", u.consecutiveDays);
            sign.put("lastSign", u.lastSign == null ? JSONObject.NULL : u.lastSign);
            sign.put("points", u.points);
            sign.put("updatedAt", u.signUpdatedAt);
            o.put("sign", sign);

            JSONArray hist = new JSONArray();
            for (Map.Entry<String, Long> e : u.signHistory.entrySet()) {
                JSONObject h = new JSONObject();
                h.put("signDate", e.getKey());
                h.put("signedAt", e.getValue());
                hist.put(h);
            }
            o.put("signHistory", hist);
            arr.put(o);
        }
        root.put("users", arr);
        writeJsonAtomic(FILE_USERS, root);
        usersDirty = false;
    }

    private void saveShopItemsLocked() throws SQLException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", SCHEMA_VERSION);
        JSONArray arr = new JSONArray();
        for (MutableShopItem s : shopItemsById.values()) {
            JSONObject o = new JSONObject();
            o.put("id", s.id);
            o.put("name", s.name);
            o.put("itemId", s.itemId);
            o.put("amount", s.amount);
            o.put("points", s.points);
            o.put("stock", s.stock == null ? JSONObject.NULL : s.stock);
            o.put("description", s.description);
            o.put("createdAt", s.createdAt);
            o.put("updatedAt", s.updatedAt);
            arr.put(o);
        }
        root.put("items", arr);
        writeJsonAtomic(FILE_SHOP, root);
    }

    private void saveCouponsLocked() throws SQLException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", SCHEMA_VERSION);
        JSONArray arr = new JSONArray();
        for (MutableCoupon c : couponsByCodeKey.values()) {
            JSONObject o = new JSONObject();
            o.put("code", c.code);
            o.put("type", c.type);
            o.put("designatedPlayer", c.designatedPlayer == null ? JSONObject.NULL : c.designatedPlayer);
            o.put("expiresAt", c.expiresAt);
            o.put("oneTimeUse", c.oneTimeUse);
            o.put("used", c.used);
            o.put("createdAt", c.createdAt);
            o.put("updatedAt", c.updatedAt);
            JSONArray items = new JSONArray();
            for (Models.CouponReward r : c.items) {
                items.put(r.toJson());
            }
            o.put("items", items);
            JSONArray usages = new JSONArray();
            for (MutableCouponUsage u : c.usages.values()) {
                JSONObject uo = new JSONObject();
                uo.put("usernameKey", u.usernameKey);
                uo.put("username", u.username);
                uo.put("usedAt", u.usedAt);
                usages.put(uo);
            }
            o.put("usages", usages);
            arr.put(o);
        }
        root.put("coupons", arr);
        writeJsonAtomic(FILE_COUPONS, root);
    }

    private void saveDeliveriesLocked() throws SQLException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("nextDeliveryId", nextDeliveryId);
        JSONArray arr = new JSONArray();
        for (MutableDelivery d : deliveriesById.values()) {
            JSONObject o = new JSONObject();
            o.put("id", d.id);
            o.put("playerNameKey", d.playerNameKey);
            o.put("playerName", d.playerName);
            o.put("sourceLabel", d.sourceLabel);
            o.put("createdAt", d.createdAt);
            JSONArray items = new JSONArray();
            for (Models.CouponReward r : d.items) {
                items.put(r.toJson());
            }
            o.put("items", items);
            arr.put(o);
        }
        root.put("deliveries", arr);
        writeJsonAtomic(FILE_DELIVERIES, root);
    }

    private void saveAdminsLocked() throws SQLException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", SCHEMA_VERSION);
        JSONArray arr = new JSONArray();
        for (MutableAdmin a : adminsByUsername.values()) {
            JSONObject o = new JSONObject();
            o.put("username", a.username);
            o.put("passwordHash", a.passwordHash);
            o.put("updatedAt", a.updatedAt);
            arr.put(o);
        }
        root.put("admins", arr);
        writeJsonAtomic(FILE_ADMIN, root);
    }

    private JSONObject readJsonWithBackup(String filename) throws SQLException {
        Path primary = dataDir.resolve(filename);
        Path backup = dataDir.resolve(filename + ".bak");
        boolean primaryExists = Files.isRegularFile(primary);
        boolean backupExists = Files.isRegularFile(backup);

        if (!primaryExists && !backupExists) {
            return null;
        }
        Exception primaryErr = null;
        if (primaryExists) {
            try {
                return parseJsonFile(primary);
            } catch (Exception ex) {
                primaryErr = ex;
            }
        }
        if (backupExists) {
            try {
                JSONObject recovered = parseJsonFile(backup);
                if (logger != null) {
                    logger.warning("检测到 JSON 数据文件损坏或缺失 (" + filename + ")，已自动从备份文件 "
                            + filename + ".bak 恢复。");
                }
                writeJsonAtomic(filename, recovered);
                return recovered;
            } catch (Exception bakEx) {
                throw new SQLException("JSON 数据文件与备份均已损坏 (" + filename + "): " + bakEx.getMessage(), bakEx);
            }
        }
        throw new SQLException("读取 JSON 数据文件失败 (" + filename + "): "
                + (primaryErr == null ? "文件为空" : primaryErr.getMessage()), primaryErr);
    }

    private static JSONObject parseJsonFile(Path file) throws IOException, JSONException {
        byte[] bytes = Files.readAllBytes(file);
        String text = new String(bytes, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            throw new JSONException("JSON 文件内容为空");
        }
        return new JSONObject(text);
    }

    private void writeJsonAtomic(String filename, JSONObject json) throws SQLException {
        Path target = dataDir.resolve(filename);
        Path tmp = dataDir.resolve(filename + ".tmp");
        Path bak = dataDir.resolve(filename + ".bak");
        byte[] data = json.toString(2).getBytes(StandardCharsets.UTF_8);
        try {
            try (FileChannel ch = FileChannel.open(tmp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(data);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            if (Files.isRegularFile(target) && Files.size(target) > 0) {
                Files.copy(target, bak, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
            throw new SQLException("原子写入 JSON 数据文件失败 (" + filename + "): " + ex.getMessage(), ex);
        }
    }

    private static String optNullableString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        String v = obj.optString(key, "");
        return v.isEmpty() ? null : v;
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}

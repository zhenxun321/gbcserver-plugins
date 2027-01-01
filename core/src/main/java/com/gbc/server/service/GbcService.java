package com.gbc.server.service;

import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.storage.DatabaseManager;
import com.gbc.server.storage.GbcRepository;
import com.gbc.server.storage.SqliteRepository;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 核心领域服务：统一承载玩家账户、白名单授权、签到积分、商城交易、兑换码、在线时长、排行榜与管理员认证。
 * 不直接依赖 Bukkit API 或具体存储引擎，密码哈希与校验均在仓储锁外执行。
 */
public final class GbcService {
    private static final DateTimeFormatter ISO_INSTANT = DateTimeFormatter.ISO_INSTANT;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    private final GbcRepository repo;
    private final AtomicReference<PluginSettings> settingsRef;

    public GbcService(GbcRepository repo, PluginSettings initialSettings) {
        this.repo = repo;
        this.settingsRef = new AtomicReference<>(initialSettings);
    }

    public GbcService(DatabaseManager db, PluginSettings initialSettings) {
        this(new SqliteRepository(db), initialSettings);
    }

    public GbcRepository getRepository() {
        return repo;
    }

    public void flushStorage() throws SQLException {
        repo.flush();
    }

    public PluginSettings getSettings() {
        return settingsRef.get();
    }

    public void updateSettings(PluginSettings next) {
        if (next != null) {
            settingsRef.set(next);
        }
    }

    // ==================== 玩家账户与白名单 ====================

    public Models.UserProfile ensurePlayerExists(final String username, final UUID realUuid) throws SQLException {
        final String trimmed = username == null ? "" : username.trim();
        final String nameKey = PasswordUtil.normalizeNameKey(trimmed);
        final String offlineUuid = PasswordUtil.offlineUuid(trimmed);
        final String uuidStr = realUuid != null ? realUuid.toString() : offlineUuid;
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.ensurePlayerExists(trimmed, nameKey, uuidStr, realUuid != null, offlineUuid, now, nowIso);
    }

    public Models.UserProfile registerPlayer(final String username, final String rawPassword, final String status) throws SQLException {
        String floodgatePrefix = getSettings().floodgatePrefix;
        if (!PasswordUtil.isValidMinecraftUsername(username, floodgatePrefix)) {
            if (floodgatePrefix != null && !floodgatePrefix.isEmpty()) {
                throw new IllegalArgumentException("用户名必须为 3-16 位字母、数字或下划线，或以 \"" + floodgatePrefix + "\" 开头的基岩版用户名（3-32 位）");
            }
            throw new IllegalArgumentException("用户名必须为 3-16 位字母、数字或下划线");
        }
        PasswordUtil.validatePasswordLength(rawPassword, 6, "密码");
        final String trimmed = username.trim();
        final String nameKey = PasswordUtil.normalizeNameKey(trimmed);
        final String hash = PasswordUtil.hashPassword(rawPassword);
        final String safeStatus = normalizeStatus(status);
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.registerPlayer(trimmed, nameKey, PasswordUtil.offlineUuid(trimmed), hash, safeStatus, now, nowIso);
    }

    public Models.UserProfile authenticateWebPlayer(final String username, final String rawPassword) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        if (nameKey.isEmpty()) {
            PasswordUtil.verifyPassword("invalid", "");
            return null;
        }
        // 先在短锁内读取哈希快照，避免在存储锁内执行耗时的 BCrypt 计算
        final GbcRepository.AuthSnapshot snapshot = repo.findPlayerAuthSnapshot(nameKey);
        if (!PasswordUtil.verifyPassword(rawPassword, snapshot.passwordHash) || snapshot.userId < 0) {
            return null;
        }
        if ("banned".equals(snapshot.status)) {
            throw new IllegalStateException("该账号已被封禁");
        }
        if (!"active".equals(snapshot.status)) {
            throw new IllegalStateException("该账号尚未激活，请联系管理员");
        }
        final long now = System.currentTimeMillis();
        final long authUntil = now + getSettings().webAuthWindowMs;
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.commitWebLogin(snapshot.userId, authUntil, now, nowIso);
    }

    public void setPlayerPassword(final String username, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 6, "密码");
        final String trimmed = username.trim();
        final String nameKey = PasswordUtil.normalizeNameKey(trimmed);
        final String hash = PasswordUtil.hashPassword(newPassword);
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        repo.setPlayerPassword(trimmed, nameKey, PasswordUtil.offlineUuid(trimmed), hash, now, nowIso);
    }

    public void clearPlayerWebAuth(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        if (nameKey.isEmpty()) {
            return;
        }
        repo.clearPlayerWebAuth(nameKey, System.currentTimeMillis());
    }

    public Models.UserProfile refreshPlayerWebAuth(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        if (nameKey.isEmpty()) {
            return null;
        }
        final Models.UserProfile existing = repo.getUserByNameKey(nameKey);
        if (existing == null) {
            return null;
        }
        if ("banned".equals(existing.status)) {
            throw new IllegalStateException("该账号已被封禁");
        }
        if (!"active".equals(existing.status)) {
            throw new IllegalStateException("该账号尚未激活，请联系管理员");
        }
        final long now = System.currentTimeMillis();
        final long authUntil = now + getSettings().webAuthWindowMs;
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.commitWebLogin(existing.id, authUntil, now, nowIso);
    }

    public boolean changePlayerPassword(final String username, final String oldPassword, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 6, "新密码");
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final GbcRepository.AuthSnapshot snapshot = repo.findPlayerAuthSnapshot(nameKey);
        // 在存储锁之外执行旧密码 BCrypt 校验与新密码哈希
        if (!PasswordUtil.verifyPassword(oldPassword, snapshot.passwordHash) || snapshot.userId < 0) {
            return false;
        }
        final String nextHash = PasswordUtil.hashPassword(newPassword);
        return repo.updatePlayerPasswordCas(snapshot.userId, snapshot.passwordHash, nextHash, System.currentTimeMillis());
    }

    public Models.WhitelistCheckResult checkPreLogin(final String username) throws SQLException {
        final PluginSettings settings = getSettings();
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();
        Models.UserProfile user = repo.getUserByNameKey(nameKey);
        if (user != null && "banned".equals(user.status)) {
            return Models.WhitelistCheckResult.deny("你的账号已被管理员封禁，无法进入服务器。");
        }
        if (settings.whitelistMode == PluginSettings.WhitelistMode.OFF) {
            return Models.WhitelistCheckResult.allow();
        }
        if (user == null) {
            return Models.WhitelistCheckResult.deny("你尚未在白名单中，请先在网页端注册或联系管理员添加。");
        }
        if (!"active".equals(user.status)) {
            return Models.WhitelistCheckResult.deny("你的账号尚未激活，请联系管理员。");
        }
        if (settings.whitelistMode == PluginSettings.WhitelistMode.WEB_AUTH) {
            if (user.authorizedUntil <= now) {
                return Models.WhitelistCheckResult.deny("请先在网页端登录后再进入服务器（登录授权有效期内可直接进服）。");
            }
        }
        return Models.WhitelistCheckResult.allow();
    }

    public Models.UserProfile getUserByName(final String username) throws SQLException {
        return repo.getUserByNameKey(PasswordUtil.normalizeNameKey(username));
    }

    public List<Models.UserProfile> listAllUsers() throws SQLException {
        return listUsersPage(500, 0);
    }

    public int countUsers() throws SQLException {
        return repo.countUsers();
    }

    public List<Models.UserProfile> listUsersPage(final int limit, final int offset) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(500, limit));
        final int safeOffset = Math.max(0, offset);
        return repo.listUsersPage(safeLimit, safeOffset);
    }

    public int countUsersFiltered(final String query, final String status) throws SQLException {
        return repo.countUsersFiltered(query, status);
    }

    public List<Models.UserProfile> listUsersFiltered(final String query, final String status,
                                                      final int limit, final int offset) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(500, limit));
        final int safeOffset = Math.max(0, offset);
        return repo.listUsersFiltered(query, status, safeLimit, safeOffset);
    }

    public Models.OverviewStats getOverviewStats() throws SQLException {
        return repo.getOverviewStats();
    }

    public boolean updateUserStatus(final String username, final String status) throws SQLException {
        final String trimmed = username == null ? "" : username.trim();
        final String nameKey = PasswordUtil.normalizeNameKey(trimmed);
        final String safeStatus = normalizeStatus(status);
        final boolean canAutoCreate = "active".equals(safeStatus)
                && PasswordUtil.isValidMinecraftUsername(trimmed, getSettings().floodgatePrefix);
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.updateUserStatus(trimmed, nameKey, PasswordUtil.offlineUuid(trimmed), safeStatus, canAutoCreate, now, nowIso);
    }

    public boolean deleteUser(final String username) throws SQLException {
        return repo.deleteUser(PasswordUtil.normalizeNameKey(username));
    }

    public Models.UserProfile adjustPoints(final String username, final int delta, final boolean absolute) throws SQLException {
        return repo.adjustPoints(PasswordUtil.normalizeNameKey(username), delta, absolute, System.currentTimeMillis());
    }

    // ==================== 每日签到与积分 ====================

    public Models.SignInResult signIn(final String username) throws SQLException {
        final PluginSettings settings = getSettings();
        if (!settings.signInEnabled) {
            return new Models.SignInResult(false, "签到功能当前已关闭。", 0, 0, 0, 0, "");
        }
        final String trimmed = username == null ? "" : username.trim();
        final String nameKey = PasswordUtil.normalizeNameKey(trimmed);
        final long now = System.currentTimeMillis();
        final ZoneOffset offset = ZoneOffset.ofHours(settings.signTimezoneOffsetHours);
        final LocalDate today = Instant.ofEpochMilli(now).atOffset(offset).toLocalDate();
        final String todayStr = DATE_FMT.format(today);
        final String yesterdayStr = DATE_FMT.format(today.minusDays(1));
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        final boolean validUsername = PasswordUtil.isValidMinecraftUsername(trimmed, settings.floodgatePrefix);
        return repo.signIn(trimmed, nameKey, PasswordUtil.offlineUuid(trimmed), validUsername,
                todayStr, yesterdayStr, settings.signBasePoints, settings.signStreakBonusPerDay,
                settings.signMaxStreakBonus, now, nowIso);
    }

    public List<String> getSignHistory(final String username, final int limit) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(90, limit));
        return repo.getSignHistory(PasswordUtil.normalizeNameKey(username), safeLimit);
    }

    // ==================== 积分商城 ====================

    public List<Models.ShopItem> listShopItems() throws SQLException {
        return repo.listShopItems();
    }

    public Models.ShopItem addShopItem(final String name, final String itemId, final int amount,
                                       final int points, final Integer stock, final String description) throws SQLException {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("商品名称不能为空");
        }
        if (itemId == null || itemId.trim().isEmpty()) {
            throw new IllegalArgumentException("物品 ID 不能为空");
        }
        if (amount < 1 || amount > getSettings().maxItemAmount) {
            throw new IllegalArgumentException("物品数量超出允许范围 (1-" + getSettings().maxItemAmount + ")");
        }
        if (points < 0) {
            throw new IllegalArgumentException("积分价格不能为负");
        }
        if (stock != null && stock < 0) {
            throw new IllegalArgumentException("库存不能为负");
        }
        final String id = "item_" + System.currentTimeMillis() + "_" + PasswordUtil.randomCouponCode(4).toLowerCase(Locale.ROOT);
        final String nowIso = ISO_INSTANT.format(Instant.now());
        final String cleanName = name.trim();
        final String cleanItemId = itemId.trim().toLowerCase(Locale.ROOT);
        final String cleanDesc = description == null ? "" : description.trim();
        return repo.addShopItem(id, cleanName, cleanItemId, amount, points, stock, cleanDesc, nowIso);
    }

    public Models.ShopItem updateShopItem(final String id, final String name, final String itemId, final int amount,
                                          final int points, final Integer stock, final String description) throws SQLException {
        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("商品 ID 不能为空");
        }
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("商品名称不能为空");
        }
        if (itemId == null || itemId.trim().isEmpty()) {
            throw new IllegalArgumentException("物品 ID 不能为空");
        }
        if (amount < 1 || amount > getSettings().maxItemAmount) {
            throw new IllegalArgumentException("物品数量超出允许范围 (1-" + getSettings().maxItemAmount + ")");
        }
        if (points < 0) {
            throw new IllegalArgumentException("积分价格不能为负");
        }
        if (stock != null && stock < 0) {
            throw new IllegalArgumentException("库存不能为负");
        }
        final String nowIso = ISO_INSTANT.format(Instant.now());
        final String cleanName = name.trim();
        final String cleanItemId = itemId.trim().toLowerCase(Locale.ROOT);
        final String cleanDesc = description == null ? "" : description.trim();
        return repo.updateShopItem(id.trim(), cleanName, cleanItemId, amount, points, stock, cleanDesc, nowIso);
    }

    public boolean deleteShopItem(final String itemIdKey) throws SQLException {
        return repo.deleteShopItem(itemIdKey);
    }

    public Models.PurchaseResult purchaseShopItem(final String username, final String shopItemId) throws SQLException {
        if (!getSettings().shopEnabled) {
            return new Models.PurchaseResult(false, "积分商城当前已关闭。", 0, -1, null);
        }
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        return repo.purchaseShopItem(PasswordUtil.normalizeNameKey(username), shopItemId, now, nowIso);
    }

    // ==================== 兑换码系统 ====================

    public Models.CouponRecord createCoupon(final String customCode, final List<Models.CouponReward> rewards,
                                            final String designatedPlayer, final int validDays,
                                            final boolean oneTimeUse) throws SQLException {
        if (rewards == null || rewards.isEmpty()) {
            throw new IllegalArgumentException("兑换码至少需要包含一个物品");
        }
        int totalAmount = 0;
        for (Models.CouponReward r : rewards) {
            if (r.itemId == null || r.itemId.trim().isEmpty() || r.amount < 1) {
                throw new IllegalArgumentException("物品 ID 或数量无效");
            }
            totalAmount += r.amount;
        }
        if (totalAmount > getSettings().maxItemAmount) {
            throw new IllegalArgumentException("物品总数超过单次上限 " + getSettings().maxItemAmount);
        }
        final String code = (customCode == null || customCode.trim().isEmpty())
                ? PasswordUtil.randomCouponCode(10)
                : customCode.trim().toUpperCase(Locale.ROOT);
        final String type = rewards.size() > 1 ? "bundle" : "item";
        final String target = (designatedPlayer == null || designatedPlayer.trim().isEmpty()) ? null : designatedPlayer.trim();
        final long now = System.currentTimeMillis();
        final long days = Math.max(1, Math.min(3650, validDays));
        final String createdIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));
        final String expiresIso = ISO_INSTANT.format(Instant.ofEpochMilli(now + days * 86_400_000L));
        return repo.createCoupon(code, type, target, expiresIso, oneTimeUse, createdIso, now, rewards);
    }

    public List<Models.CouponRecord> listCoupons() throws SQLException {
        return listCouponsPage(300, 0);
    }

    public int countCoupons() throws SQLException {
        return repo.countCoupons();
    }

    public List<Models.CouponRecord> listCouponsPage(final int limit, final int offset) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(300, limit));
        final int safeOffset = Math.max(0, offset);
        return repo.listCouponsPage(safeLimit, safeOffset);
    }

    public boolean deleteCoupon(final String code) throws SQLException {
        return repo.deleteCoupon(code);
    }

    public Models.RedeemResult redeemCoupon(final String username, final String rawCode) throws SQLException {
        if (!getSettings().couponEnabled) {
            return new Models.RedeemResult(false, "兑换码功能当前已关闭。", -1, null);
        }
        final String code = rawCode == null ? "" : rawCode.trim();
        if (code.isEmpty()) {
            return new Models.RedeemResult(false, "请输入兑换码。", -1, null);
        }
        final String trimmed = username == null ? "" : username.trim();
        return repo.redeemCoupon(trimmed, PasswordUtil.normalizeNameKey(trimmed), code, System.currentTimeMillis());
    }

    // ==================== 待发货防丢账本 ====================

    public List<Models.PendingDelivery> getPendingDeliveries(final String username) throws SQLException {
        return repo.getPendingDeliveries(PasswordUtil.normalizeNameKey(username));
    }

    public boolean completePendingDelivery(final long deliveryId) throws SQLException {
        return repo.completePendingDelivery(deliveryId);
    }

    // ==================== 在线时长与排行榜 ====================

    public void addOnlineTime(final String username, final long deltaMs) throws SQLException {
        if (deltaMs <= 0) {
            return;
        }
        repo.addOnlineTime(PasswordUtil.normalizeNameKey(username), deltaMs, System.currentTimeMillis());
    }

    public List<Models.LeaderboardEntry> getLeaderboard(final String sortBy, final int limit) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(100, limit));
        final boolean byTime = "time".equalsIgnoreCase(sortBy) || "online".equalsIgnoreCase(sortBy);
        return repo.getLeaderboard(byTime, safeLimit);
    }

    // ==================== Web 管理员账户 ====================

    public boolean hasAdminUser() throws SQLException {
        return repo.hasAdminUser();
    }

    public void setAdminAccount(final String username, final String rawPassword) throws SQLException {
        if (username == null || username.trim().length() < 3 || username.trim().length() > 32) {
            throw new IllegalArgumentException("管理员用户名长度需在 3-32 位之间");
        }
        PasswordUtil.validatePasswordLength(rawPassword, 8, "管理员密码");
        final String cleanUser = username.trim();
        final String hash = PasswordUtil.hashPassword(rawPassword);
        repo.setAdminAccount(cleanUser, hash, System.currentTimeMillis());
    }

    public boolean verifyAdminLogin(final String username, final String rawPassword) throws SQLException {
        final String cleanUser = username == null ? "" : username.trim();
        final String hash = repo.findAdminPasswordHash(cleanUser);
        return PasswordUtil.verifyPassword(rawPassword, hash);
    }

    public boolean changeAdminPassword(final String username, final String oldPassword, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 8, "管理员新密码");
        final String cleanUser = username == null ? "" : username.trim();
        final String currentHash = repo.findAdminPasswordHash(cleanUser);
        // 在存储锁之外执行旧密码 BCrypt 校验与新密码哈希
        if (!PasswordUtil.verifyPassword(oldPassword, currentHash) || currentHash == null) {
            return false;
        }
        final String nextHash = PasswordUtil.hashPassword(newPassword);
        return repo.updateAdminPasswordCas(cleanUser, currentHash, nextHash, System.currentTimeMillis());
    }

    private static String normalizeStatus(String status) {
        if ("banned".equalsIgnoreCase(status)) {
            return "banned";
        }
        if ("inactive".equalsIgnoreCase(status)) {
            return "inactive";
        }
        return "active";
    }
}

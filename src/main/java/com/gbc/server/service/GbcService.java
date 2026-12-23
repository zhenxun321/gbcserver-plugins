package com.gbc.server.service;

import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.storage.DatabaseManager;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 核心领域服务：统一承载玩家账户、白名单授权、签到积分、商城交易、兑换码、在线时长、排行榜与管理员认证。
 * 不直接依赖 Bukkit API，便于单元测试与跨线程异步调用。
 */
public final class GbcService {
    private static final DateTimeFormatter ISO_INSTANT = DateTimeFormatter.ISO_INSTANT;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    private final DatabaseManager db;
    private final AtomicReference<PluginSettings> settingsRef;

    public GbcService(DatabaseManager db, PluginSettings initialSettings) {
        this.db = db;
        this.settingsRef = new AtomicReference<>(initialSettings);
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
        final String uuidStr = realUuid != null ? realUuid.toString() : PasswordUtil.offlineUuid(trimmed);
        final long now = System.currentTimeMillis();
        final String nowIso = ISO_INSTANT.format(Instant.ofEpochMilli(now));

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing != null) {
                    if (realUuid != null && !uuidStr.equalsIgnoreCase(existing.uuid) && !uuidExistsForOtherTx(conn, uuidStr, existing.id)) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE users SET name = ?, uuid = ?, last_login = ?, updated_at = ? WHERE id = ?")) {
                            ps.setString(1, trimmed);
                            ps.setString(2, uuidStr);
                            ps.setString(3, nowIso);
                            ps.setLong(4, now);
                            ps.setLong(5, existing.id);
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE users SET name = ?, last_login = ?, updated_at = ? WHERE id = ?")) {
                            ps.setString(1, trimmed);
                            ps.setString(2, nowIso);
                            ps.setLong(3, now);
                            ps.setLong(4, existing.id);
                            ps.executeUpdate();
                        }
                    }
                    ensureSignAccountTx(conn, existing.id, now);
                    return findUserByIdTx(conn, existing.id);
                }
                String safeUuid = uuidExistsForOtherTx(conn, uuidStr, -1L) ? PasswordUtil.offlineUuid(trimmed) : uuidStr;
                long userId = insertUserTx(conn, trimmed, nameKey, safeUuid, "", "active", nowIso, now);
                ensureSignAccountTx(conn, userId, now);
                return findUserByIdTx(conn, userId);
            }
        });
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

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing != null) {
                    if (existing.hasPassword) {
                        throw new IllegalStateException("该游戏账号已注册");
                    }
                    throw new IllegalStateException("该游戏账号已存在白名单记录，请在游戏内执行 /gbc passwd <密码> 设置网页密码，或联系管理员处理");
                }
                long userId = insertUserTx(conn, trimmed, nameKey, PasswordUtil.offlineUuid(trimmed), hash, safeStatus, nowIso, now);
                ensureSignAccountTx(conn, userId, now);
                return findUserByIdTx(conn, userId);
            }
        });
    }

    private static final class AuthSnapshot {
        final long userId;
        final String passwordHash;
        final String status;

        AuthSnapshot(long userId, String passwordHash, String status) {
            this.userId = userId;
            this.passwordHash = passwordHash;
            this.status = status;
        }
    }

    public Models.UserProfile authenticateWebPlayer(final String username, final String rawPassword) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        if (nameKey.isEmpty()) {
            PasswordUtil.verifyPassword("invalid", "");
            return null;
        }

        // 先在短锁内读取哈希快照，避免在全局 dbLock 内执行耗时的 BCrypt 计算
        final AuthSnapshot snapshot = db.withConnection(new DatabaseManager.SqlCallback<AuthSnapshot>() {
            @Override
            public AuthSnapshot execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, password_hash, status FROM users WHERE name_key = ?")) {
                    ps.setString(1, nameKey);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new AuthSnapshot(
                                    rs.getLong("id"),
                                    rs.getString("password_hash"),
                                    rs.getString("status"));
                        }
                    }
                }
                return new AuthSnapshot(-1L, null, null);
            }
        });

        // 在 dbLock 之外执行 BCrypt 校验（用户不存在时也会走虚拟哈希防计时侧信道）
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

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                String currentStatus = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status FROM users WHERE id = ?")) {
                    ps.setLong(1, snapshot.userId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            currentStatus = rs.getString("status");
                        }
                    }
                }
                if (currentStatus == null) {
                    return null;
                }
                if ("banned".equals(currentStatus)) {
                    throw new IllegalStateException("该账号已被封禁");
                }
                if (!"active".equals(currentStatus)) {
                    throw new IllegalStateException("该账号尚未激活，请联系管理员");
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET authorized_until = ?, last_login = ?, updated_at = ? WHERE id = ?")) {
                    ps.setLong(1, authUntil);
                    ps.setString(2, nowIso);
                    ps.setLong(3, now);
                    ps.setLong(4, snapshot.userId);
                    ps.executeUpdate();
                }
                return findUserByIdTx(conn, snapshot.userId);
            }
        });
    }

    public void setPlayerPassword(final String username, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 6, "密码");
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final String hash = PasswordUtil.hashPassword(newPassword);
        final long now = System.currentTimeMillis();
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing == null) {
                    long userId = insertUserTx(conn, username.trim(), nameKey,
                            PasswordUtil.offlineUuid(username.trim()), hash, "active",
                            ISO_INSTANT.format(Instant.ofEpochMilli(now)), now);
                    ensureSignAccountTx(conn, userId, now);
                } else {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE users SET password_hash = ?, authorized_until = 0, updated_at = ? WHERE id = ?")) {
                        ps.setString(1, hash);
                        ps.setLong(2, now);
                        ps.setLong(3, existing.id);
                        ps.executeUpdate();
                    }
                }
                return null;
            }
        });
    }

    public void clearPlayerWebAuth(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        if (nameKey.isEmpty()) {
            return;
        }
        final long now = System.currentTimeMillis();
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET authorized_until = 0, updated_at = ? WHERE name_key = ?")) {
                    ps.setLong(1, now);
                    ps.setString(2, nameKey);
                    ps.executeUpdate();
                }
                return null;
            }
        });
    }

    public boolean changePlayerPassword(final String username, final String oldPassword, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 6, "新密码");
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final AuthSnapshot snapshot = db.withConnection(new DatabaseManager.SqlCallback<AuthSnapshot>() {
            @Override
            public AuthSnapshot execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, password_hash, status FROM users WHERE name_key = ?")) {
                    ps.setString(1, nameKey);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new AuthSnapshot(
                                    rs.getLong("id"),
                                    rs.getString("password_hash"),
                                    rs.getString("status"));
                        }
                    }
                }
                return new AuthSnapshot(-1L, null, null);
            }
        });
        // 在 dbLock 之外执行旧密码 BCrypt 校验与新密码哈希
        if (!PasswordUtil.verifyPassword(oldPassword, snapshot.passwordHash) || snapshot.userId < 0) {
            return false;
        }
        final String nextHash = PasswordUtil.hashPassword(newPassword);
        final long now = System.currentTimeMillis();
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET password_hash = ?, authorized_until = 0, updated_at = ? WHERE id = ? AND password_hash = ?")) {
                    ps.setString(1, nextHash);
                    ps.setLong(2, now);
                    ps.setLong(3, snapshot.userId);
                    ps.setString(4, snapshot.passwordHash);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    public Models.WhitelistCheckResult checkPreLogin(final String username) throws SQLException {
        final PluginSettings settings = getSettings();
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();

        return db.withConnection(new DatabaseManager.SqlCallback<Models.WhitelistCheckResult>() {
            @Override
            public Models.WhitelistCheckResult execute(Connection conn) throws SQLException {
                Models.UserProfile user = findUserByNameKeyTx(conn, nameKey);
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
        });
    }

    public Models.UserProfile getUserByName(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        return db.withConnection(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                return findUserByNameKeyTx(conn, nameKey);
            }
        });
    }

    public List<Models.UserProfile> listAllUsers() throws SQLException {
        return listUsersPage(500, 0);
    }

    public int countUsers() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Integer>() {
            @Override
            public Integer execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM users");
                     ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public List<Models.UserProfile> listUsersPage(final int limit, final int offset) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(500, limit));
        final int safeOffset = Math.max(0, offset);
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.UserProfile>>() {
            @Override
            public List<Models.UserProfile> execute(Connection conn) throws SQLException {
                List<Models.UserProfile> list = new ArrayList<>();
                String sql = "SELECT u.id, u.name, u.uuid, u.status, u.join_date, u.online_time_ms, "
                        + "u.last_login, u.authorized_until, u.password_hash, "
                        + "COALESCE(s.total_days, 0) AS total_days, COALESCE(s.consecutive_days, 0) AS consecutive_days, "
                        + "s.last_sign, COALESCE(s.points, 0) AS points "
                        + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id "
                        + "ORDER BY u.id DESC LIMIT ? OFFSET ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, safeLimit);
                    ps.setInt(2, safeOffset);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            list.add(mapUserProfile(rs));
                        }
                    }
                }
                return list;
            }
        });
    }

    public boolean updateUserStatus(final String username, final String status) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final String safeStatus = normalizeStatus(status);
        final long now = System.currentTimeMillis();
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing == null) {
                    if ("active".equals(safeStatus) && PasswordUtil.isValidMinecraftUsername(username, getSettings().floodgatePrefix)) {
                        long id = insertUserTx(conn, username.trim(), nameKey,
                                PasswordUtil.offlineUuid(username.trim()), "", "active",
                                ISO_INSTANT.format(Instant.ofEpochMilli(now)), now);
                        ensureSignAccountTx(conn, id, now);
                        return true;
                    }
                    return false;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET status = ?, updated_at = ? WHERE id = ?")) {
                    ps.setString(1, safeStatus);
                    ps.setLong(2, now);
                    ps.setLong(3, existing.id);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    public boolean deleteUser(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM users WHERE name_key = ?")) {
                    ps.setString(1, nameKey);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    public Models.UserProfile adjustPoints(final String username, final int delta, final boolean absolute) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing == null) {
                    return null;
                }
                ensureSignAccountTx(conn, existing.id, now);
                long computed = absolute ? (long) delta : ((long) existing.points + (long) delta);
                int nextPoints = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, computed));
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE sign_accounts SET points = ?, updated_at = ? WHERE user_id = ?")) {
                    ps.setInt(1, nextPoints);
                    ps.setLong(2, now);
                    ps.setLong(3, existing.id);
                    ps.executeUpdate();
                }
                return findUserByIdTx(conn, existing.id);
            }
        });
    }

    // ==================== 每日签到与积分 ====================

    public Models.SignInResult signIn(final String username) throws SQLException {
        final PluginSettings settings = getSettings();
        if (!settings.signInEnabled) {
            return new Models.SignInResult(false, "签到功能当前已关闭。", 0, 0, 0, 0, "");
        }
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();
        final ZoneOffset offset = ZoneOffset.ofHours(settings.signTimezoneOffsetHours);
        final LocalDate today = Instant.ofEpochMilli(now).atOffset(offset).toLocalDate();
        final String todayStr = DATE_FMT.format(today);
        final String yesterdayStr = DATE_FMT.format(today.minusDays(1));

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.SignInResult>() {
            @Override
            public Models.SignInResult execute(Connection conn) throws SQLException {
                Models.UserProfile user = findUserByNameKeyTx(conn, nameKey);
                if (user == null) {
                    if (!PasswordUtil.isValidMinecraftUsername(username, settings.floodgatePrefix)) {
                        return new Models.SignInResult(false, "玩家账户不存在。", 0, 0, 0, 0, todayStr);
                    }
                    long id = insertUserTx(conn, username.trim(), nameKey,
                            PasswordUtil.offlineUuid(username.trim()), "", "active",
                            ISO_INSTANT.format(Instant.ofEpochMilli(now)), now);
                    ensureSignAccountTx(conn, id, now);
                    user = findUserByIdTx(conn, id);
                }
                if ("banned".equals(user.status)) {
                    return new Models.SignInResult(false, "账号已被封禁，无法签到。", 0, user.points, user.totalDays, user.consecutiveDays, todayStr);
                }
                ensureSignAccountTx(conn, user.id, now);
                if (todayStr.equals(user.lastSign)) {
                    return new Models.SignInResult(false, "今日已签到，明天再来吧！", 0, user.points, user.totalDays, user.consecutiveDays, todayStr);
                }
                int nextConsecutive = yesterdayStr.equals(user.lastSign) ? (user.consecutiveDays + 1) : 1;
                int nextTotal = user.totalDays + 1;
                long rawBonus = Math.max(0L, (long) (nextConsecutive - 1)) * (long) settings.signStreakBonusPerDay;
                int bonus = (int) Math.min((long) settings.signMaxStreakBonus, rawBonus);
                int earned = (int) Math.min(Integer.MAX_VALUE, (long) settings.signBasePoints + (long) bonus);
                int nextPoints = (int) Math.min(Integer.MAX_VALUE, (long) user.points + (long) earned);

                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE sign_accounts SET total_days = ?, consecutive_days = ?, last_sign = ?, points = ?, updated_at = ? WHERE user_id = ?")) {
                    ps.setInt(1, nextTotal);
                    ps.setInt(2, nextConsecutive);
                    ps.setString(3, todayStr);
                    ps.setInt(4, nextPoints);
                    ps.setLong(5, now);
                    ps.setLong(6, user.id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT OR IGNORE INTO sign_history(user_id, sign_date, signed_at) VALUES(?, ?, ?)")) {
                    ps.setLong(1, user.id);
                    ps.setString(2, todayStr);
                    ps.setLong(3, now);
                    ps.executeUpdate();
                }
                return new Models.SignInResult(true,
                        "签到成功！获得 " + earned + " 积分（连续 " + nextConsecutive + " 天）",
                        earned, nextPoints, nextTotal, nextConsecutive, todayStr);
            }
        });
    }

    public List<String> getSignHistory(final String username, final int limit) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final int safeLimit = Math.max(1, Math.min(90, limit));
        return db.withConnection(new DatabaseManager.SqlCallback<List<String>>() {
            @Override
            public List<String> execute(Connection conn) throws SQLException {
                List<String> dates = new ArrayList<>();
                String sql = "SELECT h.sign_date FROM sign_history h "
                        + "JOIN users u ON u.id = h.user_id "
                        + "WHERE u.name_key = ? ORDER BY h.sign_date DESC LIMIT ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, nameKey);
                    ps.setInt(2, safeLimit);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            dates.add(rs.getString(1));
                        }
                    }
                }
                return dates;
            }
        });
    }

    // ==================== 积分商城 ====================

    public List<Models.ShopItem> listShopItems() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.ShopItem>>() {
            @Override
            public List<Models.ShopItem> execute(Connection conn) throws SQLException {
                List<Models.ShopItem> list = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, name, item_id, amount, points, stock, description, created_at "
                                + "FROM shop_items ORDER BY created_at DESC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object stockObj = rs.getObject("stock");
                        Integer stock = stockObj == null ? null : rs.getInt("stock");
                        list.add(new Models.ShopItem(
                                rs.getString("id"),
                                rs.getString("name"),
                                rs.getString("item_id"),
                                rs.getInt("amount"),
                                rs.getInt("points"),
                                stock,
                                rs.getString("description"),
                                rs.getString("created_at")
                        ));
                    }
                }
                return list;
            }
        });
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

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.ShopItem>() {
            @Override
            public Models.ShopItem execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO shop_items(id, name, item_id, amount, points, stock, description, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, id);
                    ps.setString(2, cleanName);
                    ps.setString(3, cleanItemId);
                    ps.setInt(4, amount);
                    ps.setInt(5, points);
                    if (stock == null) {
                        ps.setNull(6, Types.INTEGER);
                    } else {
                        ps.setInt(6, stock);
                    }
                    ps.setString(7, cleanDesc);
                    ps.setString(8, nowIso);
                    ps.setString(9, nowIso);
                    ps.executeUpdate();
                }
                return new Models.ShopItem(id, cleanName, cleanItemId, amount, points, stock, cleanDesc, nowIso);
            }
        });
    }

    public boolean deleteShopItem(final String itemIdKey) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM shop_items WHERE id = ?")) {
                    ps.setString(1, itemIdKey);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    /**
     * 原子化购买：扣积分 + 扣库存 + 写入 pending_deliveries 发货账本。
     * 无论玩家在游戏内还是网页端购买，均先落盘账本再由 ItemDeliveryService 即时发货（离线则下次进服自动补发）。
     */
    public Models.PurchaseResult purchaseShopItem(final String username, final String shopItemId) throws SQLException {
        if (!getSettings().shopEnabled) {
            return new Models.PurchaseResult(false, "积分商城当前已关闭。", 0, -1, null);
        }
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.PurchaseResult>() {
            @Override
            public Models.PurchaseResult execute(Connection conn) throws SQLException {
                Models.UserProfile user = findUserByNameKeyTx(conn, nameKey);
                if (user == null) {
                    return new Models.PurchaseResult(false, "玩家账户不存在。", 0, -1, null);
                }
                if ("banned".equals(user.status)) {
                    return new Models.PurchaseResult(false, "账号已被封禁，无法购买。", user.points, -1, null);
                }
                Models.ShopItem item = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, name, item_id, amount, points, stock, description, created_at FROM shop_items WHERE id = ?")) {
                    ps.setString(1, shopItemId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            Object stockObj = rs.getObject("stock");
                            Integer stock = stockObj == null ? null : rs.getInt("stock");
                            item = new Models.ShopItem(
                                    rs.getString("id"), rs.getString("name"), rs.getString("item_id"),
                                    rs.getInt("amount"), rs.getInt("points"), stock,
                                    rs.getString("description"), rs.getString("created_at"));
                        }
                    }
                }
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
                if (item.stock != null) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE shop_items SET stock = stock - 1, updated_at = ? WHERE id = ? AND stock > 0")) {
                        ps.setString(1, ISO_INSTANT.format(Instant.ofEpochMilli(now)));
                        ps.setString(2, item.id);
                        if (ps.executeUpdate() == 0) {
                            return new Models.PurchaseResult(false, "该商品已售罄。", user.points, -1, null);
                        }
                    }
                }
                int remaining = user.points - item.points;
                ensureSignAccountTx(conn, user.id, now);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE sign_accounts SET points = ?, updated_at = ? WHERE user_id = ?")) {
                    ps.setInt(1, remaining);
                    ps.setLong(2, now);
                    ps.setLong(3, user.id);
                    ps.executeUpdate();
                }
                List<Models.CouponReward> rewards = Collections.singletonList(new Models.CouponReward(item.itemId, item.amount));
                long deliveryId = enqueueDeliveryTx(conn, nameKey, user.name, "商城购买: " + item.name, rewards, now);
                return new Models.PurchaseResult(true, "购买成功！物品将立即发放到你的背包（离线则下次进服自动领取）。",
                        remaining, deliveryId, rewards);
            }
        });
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

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.CouponRecord>() {
            @Override
            public Models.CouponRecord execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO coupons(code, type, designated_player, expires_at, one_time_use, used, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, 0, ?, ?)")) {
                    ps.setString(1, code);
                    ps.setString(2, type);
                    if (target == null) {
                        ps.setNull(3, Types.VARCHAR);
                    } else {
                        ps.setString(3, target);
                    }
                    ps.setString(4, expiresIso);
                    ps.setInt(5, oneTimeUse ? 1 : 0);
                    ps.setString(6, createdIso);
                    ps.setLong(7, now);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO coupon_items(coupon_code, position, item_id, amount) VALUES(?, ?, ?, ?)")) {
                    for (int i = 0; i < rewards.size(); i++) {
                        Models.CouponReward r = rewards.get(i);
                        ps.setString(1, code);
                        ps.setInt(2, i);
                        ps.setString(3, r.itemId.trim().toLowerCase(Locale.ROOT));
                        ps.setInt(4, r.amount);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return new Models.CouponRecord(code, type, target, expiresIso, oneTimeUse, false, createdIso, rewards);
            }
        });
    }

    public List<Models.CouponRecord> listCoupons() throws SQLException {
        return listCouponsPage(300, 0);
    }

    public int countCoupons() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Integer>() {
            @Override
            public Integer execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM coupons");
                     ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public List<Models.CouponRecord> listCouponsPage(final int limit, final int offset) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(300, limit));
        final int safeOffset = Math.max(0, offset);
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.CouponRecord>>() {
            @Override
            public List<Models.CouponRecord> execute(Connection conn) throws SQLException {
                List<Models.CouponRecord> list = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT code, type, designated_player, expires_at, one_time_use, used, created_at "
                                + "FROM coupons ORDER BY updated_at DESC LIMIT ? OFFSET ?")) {
                    ps.setInt(1, safeLimit);
                    ps.setInt(2, safeOffset);
                    try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String code = rs.getString("code");
                        List<Models.CouponReward> items = loadCouponItemsTx(conn, code);
                        list.add(new Models.CouponRecord(
                                code,
                                rs.getString("type"),
                                rs.getString("designated_player"),
                                rs.getString("expires_at"),
                                rs.getInt("one_time_use") == 1,
                                rs.getInt("used") == 1,
                                rs.getString("created_at"),
                                items
                        ));
                    }
                    }
                }
                return list;
            }
        });
    }

    public boolean deleteCoupon(final String code) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM coupons WHERE code = ?")) {
                    ps.setString(1, code);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    public Models.RedeemResult redeemCoupon(final String username, final String rawCode) throws SQLException {
        if (!getSettings().couponEnabled) {
            return new Models.RedeemResult(false, "兑换码功能当前已关闭。", -1, null);
        }
        final String code = rawCode == null ? "" : rawCode.trim();
        if (code.isEmpty()) {
            return new Models.RedeemResult(false, "请输入兑换码。", -1, null);
        }
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();

        return db.inTransaction(new DatabaseManager.SqlCallback<Models.RedeemResult>() {
            @Override
            public Models.RedeemResult execute(Connection conn) throws SQLException {
                Models.UserProfile user = findUserByNameKeyTx(conn, nameKey);
                if (user != null && "banned".equals(user.status)) {
                    return new Models.RedeemResult(false, "账号已被封禁，无法使用兑换码。", -1, null);
                }
                String actualCode;
                String designated;
                String expiresAt;
                boolean oneTime;
                boolean used;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT code, designated_player, expires_at, one_time_use, used FROM coupons WHERE code = ?")) {
                    ps.setString(1, code);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return new Models.RedeemResult(false, "兑换码不存在或已失效。", -1, null);
                        }
                        actualCode = rs.getString("code");
                        designated = rs.getString("designated_player");
                        expiresAt = rs.getString("expires_at");
                        oneTime = rs.getInt("one_time_use") == 1;
                        used = rs.getInt("used") == 1;
                    }
                }
                if (oneTime && used) {
                    return new Models.RedeemResult(false, "该兑换码已被使用。", -1, null);
                }
                try {
                    Instant exp = Instant.parse(expiresAt);
                    if (exp.toEpochMilli() <= now) {
                        return new Models.RedeemResult(false, "该兑换码已过期。", -1, null);
                    }
                } catch (Exception ex) {
                    return new Models.RedeemResult(false, "兑换码有效期配置异常，无法使用。", -1, null);
                }
                if (designated != null && !designated.trim().isEmpty()
                        && !PasswordUtil.normalizeNameKey(designated).equals(nameKey)) {
                    return new Models.RedeemResult(false, "该兑换码仅限指定玩家 " + designated + " 使用。", -1, null);
                }
                // 检查该玩家是否已领取过
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT 1 FROM coupon_usages WHERE coupon_code = ? AND username_key = ?")) {
                    ps.setString(1, actualCode);
                    ps.setString(2, nameKey);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new Models.RedeemResult(false, "你已经领取过该兑换码。", -1, null);
                        }
                    }
                }
                List<Models.CouponReward> rewards = loadCouponItemsTx(conn, actualCode);
                if (rewards.isEmpty()) {
                    return new Models.RedeemResult(false, "兑换码奖励配置为空。", -1, null);
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO coupon_usages(coupon_code, username_key, username, used_at) VALUES(?, ?, ?, ?)")) {
                    ps.setString(1, actualCode);
                    ps.setString(2, nameKey);
                    ps.setString(3, username.trim());
                    ps.setLong(4, now);
                    ps.executeUpdate();
                }
                if (oneTime) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE coupons SET used = 1, updated_at = ? WHERE code = ?")) {
                        ps.setLong(1, now);
                        ps.setString(2, actualCode);
                        ps.executeUpdate();
                    }
                }
                long deliveryId = enqueueDeliveryTx(conn, nameKey, username.trim(), "兑换码: " + actualCode, rewards, now);
                return new Models.RedeemResult(true, "兑换成功！", deliveryId, rewards);
            }
        });
    }

    // ==================== 待发货防丢账本 ====================

    public List<Models.PendingDelivery> getPendingDeliveries(final String username) throws SQLException {
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.PendingDelivery>>() {
            @Override
            public List<Models.PendingDelivery> execute(Connection conn) throws SQLException {
                List<Models.PendingDelivery> list = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, player_name, source_label, items_json, created_at "
                                + "FROM pending_deliveries WHERE player_name_key = ? ORDER BY id ASC")) {
                    ps.setString(1, nameKey);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            list.add(new Models.PendingDelivery(
                                    rs.getLong("id"),
                                    rs.getString("player_name"),
                                    rs.getString("source_label"),
                                    deserializeRewards(rs.getString("items_json")),
                                    rs.getLong("created_at")
                            ));
                        }
                    }
                }
                return list;
            }
        });
    }

    public boolean completePendingDelivery(final long deliveryId) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM pending_deliveries WHERE id = ?")) {
                    ps.setLong(1, deliveryId);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    // ==================== 在线时长与排行榜 ====================

    public void addOnlineTime(final String username, final long deltaMs) throws SQLException {
        if (deltaMs <= 0) {
            return;
        }
        final String nameKey = PasswordUtil.normalizeNameKey(username);
        final long now = System.currentTimeMillis();
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET online_time_ms = online_time_ms + ?, updated_at = ? WHERE name_key = ?")) {
                    ps.setLong(1, deltaMs);
                    ps.setLong(2, now);
                    ps.setString(3, nameKey);
                    ps.executeUpdate();
                }
                return null;
            }
        });
    }

    public List<Models.LeaderboardEntry> getLeaderboard(final String sortBy, final int limit) throws SQLException {
        final int safeLimit = Math.max(1, Math.min(100, limit));
        final boolean byTime = "time".equalsIgnoreCase(sortBy) || "online".equalsIgnoreCase(sortBy);
        final String orderClause = byTime
                ? "u.online_time_ms DESC, COALESCE(s.points, 0) DESC"
                : "COALESCE(s.points, 0) DESC, u.online_time_ms DESC";

        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.LeaderboardEntry>>() {
            @Override
            public List<Models.LeaderboardEntry> execute(Connection conn) throws SQLException {
                List<Models.LeaderboardEntry> list = new ArrayList<>();
                String sql = "SELECT u.name, COALESCE(s.points, 0) AS points, COALESCE(s.total_days, 0) AS total_days, u.online_time_ms "
                        + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id "
                        + "WHERE u.status != 'banned' "
                        + "ORDER BY " + orderClause + " LIMIT ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, safeLimit);
                    try (ResultSet rs = ps.executeQuery()) {
                        int rank = 1;
                        while (rs.next()) {
                            list.add(new Models.LeaderboardEntry(
                                    rank++,
                                    rs.getString("name"),
                                    rs.getInt("points"),
                                    rs.getInt("total_days"),
                                    rs.getLong("online_time_ms")
                            ));
                        }
                    }
                }
                return list;
            }
        });
    }

    // ==================== Web 管理员账户 ====================

    public boolean hasAdminUser() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM admin_users");
                     ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getInt(1) > 0;
                }
            }
        });
    }

    public void setAdminAccount(final String username, final String rawPassword) throws SQLException {
        if (username == null || username.trim().length() < 3 || username.trim().length() > 32) {
            throw new IllegalArgumentException("管理员用户名长度需在 3-32 位之间");
        }
        PasswordUtil.validatePasswordLength(rawPassword, 8, "管理员密码");
        final String cleanUser = username.trim();
        final String hash = PasswordUtil.hashPassword(rawPassword);
        final long now = System.currentTimeMillis();
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM admin_users")) {
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO admin_users(username, password_hash, updated_at) VALUES(?, ?, ?)")) {
                    ps.setString(1, cleanUser);
                    ps.setString(2, hash);
                    ps.setLong(3, now);
                    ps.executeUpdate();
                }
                return null;
            }
        });
    }

    public boolean verifyAdminLogin(final String username, final String rawPassword) throws SQLException {
        final String cleanUser = username == null ? "" : username.trim();
        final String hash = db.withConnection(new DatabaseManager.SqlCallback<String>() {
            @Override
            public String execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT password_hash FROM admin_users WHERE username = ?")) {
                    ps.setString(1, cleanUser);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return rs.getString(1);
                        }
                    }
                }
                return null;
            }
        });
        return PasswordUtil.verifyPassword(rawPassword, hash);
    }

    public boolean changeAdminPassword(final String username, final String oldPassword, final String newPassword) throws SQLException {
        PasswordUtil.validatePasswordLength(newPassword, 8, "管理员新密码");
        final String cleanUser = username == null ? "" : username.trim();
        final String currentHash = db.withConnection(new DatabaseManager.SqlCallback<String>() {
            @Override
            public String execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT password_hash FROM admin_users WHERE username = ?")) {
                    ps.setString(1, cleanUser);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return rs.getString(1);
                        }
                    }
                }
                return null;
            }
        });
        // 在 dbLock 之外执行旧密码 BCrypt 校验与新密码哈希
        if (!PasswordUtil.verifyPassword(oldPassword, currentHash) || currentHash == null) {
            return false;
        }
        final String nextHash = PasswordUtil.hashPassword(newPassword);
        final long now = System.currentTimeMillis();
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE admin_users SET password_hash = ?, updated_at = ? WHERE username = ? AND password_hash = ?")) {
                    ps.setString(1, nextHash);
                    ps.setLong(2, now);
                    ps.setString(3, cleanUser);
                    ps.setString(4, currentHash);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    // ==================== 内部辅助方法 ====================

    private static long insertUserTx(Connection conn, String name, String nameKey, String uuid,
                                     String passwordHash, String status, String joinDate, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO users(name, name_key, uuid, password_hash, status, join_date, online_time_ms, last_login, authorized_until, created_at, updated_at) "
                        + "VALUES(?, ?, ?, ?, ?, ?, 0, ?, 0, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, nameKey);
            ps.setString(3, uuid);
            ps.setString(4, passwordHash);
            ps.setString(5, status);
            ps.setString(6, joinDate);
            ps.setString(7, joinDate);
            ps.setLong(8, now);
            ps.setLong(9, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("插入用户失败，未生成主键");
    }

    private static void ensureSignAccountTx(Connection conn, long userId, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO sign_accounts(user_id, total_days, consecutive_days, last_sign, points, updated_at) "
                        + "VALUES(?, 0, 0, NULL, 0, ?)")) {
            ps.setLong(1, userId);
            ps.setLong(2, now);
            ps.executeUpdate();
        }
    }

    private static Models.UserProfile findUserByNameKeyTx(Connection conn, String nameKey) throws SQLException {
        String sql = "SELECT u.id, u.name, u.uuid, u.status, u.join_date, u.online_time_ms, "
                + "u.last_login, u.authorized_until, u.password_hash, "
                + "COALESCE(s.total_days, 0) AS total_days, COALESCE(s.consecutive_days, 0) AS consecutive_days, "
                + "s.last_sign, COALESCE(s.points, 0) AS points "
                + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id WHERE u.name_key = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, nameKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapUserProfile(rs) : null;
            }
        }
    }

    private static Models.UserProfile findUserByIdTx(Connection conn, long userId) throws SQLException {
        String sql = "SELECT u.id, u.name, u.uuid, u.status, u.join_date, u.online_time_ms, "
                + "u.last_login, u.authorized_until, u.password_hash, "
                + "COALESCE(s.total_days, 0) AS total_days, COALESCE(s.consecutive_days, 0) AS consecutive_days, "
                + "s.last_sign, COALESCE(s.points, 0) AS points "
                + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id WHERE u.id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapUserProfile(rs) : null;
            }
        }
    }

    private static Models.UserProfile mapUserProfile(ResultSet rs) throws SQLException {
        String hash = rs.getString("password_hash");
        return new Models.UserProfile(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("uuid"),
                rs.getString("status"),
                rs.getString("join_date"),
                rs.getLong("online_time_ms"),
                rs.getString("last_login"),
                rs.getLong("authorized_until"),
                rs.getInt("total_days"),
                rs.getInt("consecutive_days"),
                rs.getString("last_sign"),
                rs.getInt("points"),
                hash != null && !hash.isEmpty()
        );
    }

    private static List<Models.CouponReward> loadCouponItemsTx(Connection conn, String code) throws SQLException {
        List<Models.CouponReward> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT item_id, amount FROM coupon_items WHERE coupon_code = ? ORDER BY position ASC")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Models.CouponReward(rs.getString("item_id"), rs.getInt("amount")));
                }
            }
        }
        return list;
    }

    private static long enqueueDeliveryTx(Connection conn, String playerNameKey, String playerName,
                                          String sourceLabel, List<Models.CouponReward> rewards, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO pending_deliveries(player_name_key, player_name, source_label, items_json, created_at) "
                        + "VALUES(?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, playerNameKey);
            ps.setString(2, playerName);
            ps.setString(3, sourceLabel);
            ps.setString(4, serializeRewards(rewards));
            ps.setLong(5, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("写入待发货账本失败");
    }

    private static String serializeRewards(List<Models.CouponReward> rewards) {
        JSONArray arr = new JSONArray();
        for (Models.CouponReward r : rewards) {
            arr.put(r.toJson());
        }
        return arr.toString();
    }

    private static List<Models.CouponReward> deserializeRewards(String json) {
        List<Models.CouponReward> list = new ArrayList<>();
        if (json == null || json.isEmpty()) {
            return list;
        }
        JSONArray arr = new JSONArray(json);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            list.add(new Models.CouponReward(obj.getString("itemId"), obj.getInt("amount")));
        }
        return list;
    }

    private static boolean uuidExistsForOtherTx(Connection conn, String uuid, long excludeUserId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM users WHERE uuid = ? AND id != ? LIMIT 1")) {
            ps.setString(1, uuid);
            ps.setLong(2, excludeUserId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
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

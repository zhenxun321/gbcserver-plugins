package com.gbc.server.storage;

import com.gbc.server.model.Models;
import com.gbc.server.service.PasswordUtil;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 基于 SQLite (DatabaseManager) 的可选存储后端实现。
 */
public final class SqliteRepository implements GbcRepository {
    private final DatabaseManager db;

    public SqliteRepository(DatabaseManager db) {
        this.db = db;
    }

    public DatabaseManager getDatabaseManager() {
        return db;
    }

    @Override
    public String getBackendName() {
        return "sqlite";
    }

    @Override
    public String getStorageLocation() {
        return db.getLocation();
    }

    // ==================== 玩家账户与白名单 ====================

    @Override
    public Models.UserProfile ensurePlayerExists(final String trimmedName, final String nameKey,
                                                 final String uuidStr, final boolean hasRealUuid,
                                                 final String fallbackOfflineUuid,
                                                 final long now, final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing != null) {
                    if (hasRealUuid && !uuidStr.equalsIgnoreCase(existing.uuid) && !uuidExistsForOtherTx(conn, uuidStr, existing.id)) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE users SET name = ?, uuid = ?, last_login = ?, updated_at = ? WHERE id = ?")) {
                            ps.setString(1, trimmedName);
                            ps.setString(2, uuidStr);
                            ps.setString(3, nowIso);
                            ps.setLong(4, now);
                            ps.setLong(5, existing.id);
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE users SET name = ?, last_login = ?, updated_at = ? WHERE id = ?")) {
                            ps.setString(1, trimmedName);
                            ps.setString(2, nowIso);
                            ps.setLong(3, now);
                            ps.setLong(4, existing.id);
                            ps.executeUpdate();
                        }
                    }
                    ensureSignAccountTx(conn, existing.id, now);
                    return findUserByIdTx(conn, existing.id);
                }
                String safeUuid = uuidExistsForOtherTx(conn, uuidStr, -1L) ? fallbackOfflineUuid : uuidStr;
                long userId = insertUserTx(conn, trimmedName, nameKey, safeUuid, "", "active", nowIso, now);
                ensureSignAccountTx(conn, userId, now);
                return findUserByIdTx(conn, userId);
            }
        });
    }

    @Override
    public Models.UserProfile registerPlayer(final String trimmedName, final String nameKey,
                                             final String offlineUuid, final String passwordHash,
                                             final String safeStatus, final long now,
                                             final String nowIso) throws SQLException {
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
                long userId = insertUserTx(conn, trimmedName, nameKey, offlineUuid, passwordHash, safeStatus, nowIso, now);
                ensureSignAccountTx(conn, userId, now);
                return findUserByIdTx(conn, userId);
            }
        });
    }

    @Override
    public AuthSnapshot findPlayerAuthSnapshot(final String nameKey) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<AuthSnapshot>() {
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
    }

    @Override
    public Models.UserProfile commitWebLogin(final long userId, final long authUntil,
                                             final long now, final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                String currentStatus = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status FROM users WHERE id = ?")) {
                    ps.setLong(1, userId);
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
                    ps.setLong(4, userId);
                    ps.executeUpdate();
                }
                return findUserByIdTx(conn, userId);
            }
        });
    }

    @Override
    public void setPlayerPassword(final String trimmedName, final String nameKey, final String offlineUuid,
                                  final String hash, final long now, final String nowIso) throws SQLException {
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing == null) {
                    long userId = insertUserTx(conn, trimmedName, nameKey, offlineUuid, hash, "active", nowIso, now);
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

    @Override
    public void clearPlayerWebAuth(final String nameKey, final long now) throws SQLException {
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

    @Override
    public boolean updatePlayerPasswordCas(final long userId, final String expectedOldHash,
                                           final String nextHash, final long now) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE users SET password_hash = ?, authorized_until = 0, updated_at = ? WHERE id = ? AND password_hash = ?")) {
                    ps.setString(1, nextHash);
                    ps.setLong(2, now);
                    ps.setLong(3, userId);
                    ps.setString(4, expectedOldHash);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    @Override
    public Models.UserProfile getUserByNameKey(final String nameKey) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Models.UserProfile>() {
            @Override
            public Models.UserProfile execute(Connection conn) throws SQLException {
                return findUserByNameKeyTx(conn, nameKey);
            }
        });
    }

    @Override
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

    @Override
    public List<Models.UserProfile> listUsersPage(final int limit, final int offset) throws SQLException {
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
                    ps.setInt(1, limit);
                    ps.setInt(2, offset);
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

    @Override
    public int countUsersFiltered(final String query, final String status) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Integer>() {
            @Override
            public Integer execute(Connection conn) throws SQLException {
                String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
                String st = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
                boolean filterStatus = !st.isEmpty() && !"all".equals(st);
                boolean filterQuery = !q.isEmpty();
                StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM users WHERE 1=1");
                if (filterStatus) {
                    sql.append(" AND LOWER(status) = ?");
                }
                if (filterQuery) {
                    sql.append(" AND (LOWER(name) LIKE ? OR LOWER(uuid) LIKE ?)");
                }
                try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                    int idx = 1;
                    if (filterStatus) {
                        ps.setString(idx++, st);
                    }
                    if (filterQuery) {
                        String pattern = "%" + q + "%";
                        ps.setString(idx++, pattern);
                        ps.setString(idx++, pattern);
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getInt(1) : 0;
                    }
                }
            }
        });
    }

    @Override
    public List<Models.UserProfile> listUsersFiltered(final String query, final String status,
                                                      final int limit, final int offset) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.UserProfile>>() {
            @Override
            public List<Models.UserProfile> execute(Connection conn) throws SQLException {
                String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
                String st = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
                boolean filterStatus = !st.isEmpty() && !"all".equals(st);
                boolean filterQuery = !q.isEmpty();
                StringBuilder sql = new StringBuilder(
                        "SELECT u.id, u.name, u.uuid, u.status, u.join_date, u.online_time_ms, "
                                + "u.last_login, u.authorized_until, u.password_hash, "
                                + "COALESCE(s.total_days, 0) AS total_days, COALESCE(s.consecutive_days, 0) AS consecutive_days, "
                                + "s.last_sign, COALESCE(s.points, 0) AS points "
                                + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id WHERE 1=1");
                if (filterStatus) {
                    sql.append(" AND LOWER(u.status) = ?");
                }
                if (filterQuery) {
                    sql.append(" AND (LOWER(u.name) LIKE ? OR LOWER(u.uuid) LIKE ?)");
                }
                sql.append(" ORDER BY u.id DESC LIMIT ? OFFSET ?");
                List<Models.UserProfile> list = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                    int idx = 1;
                    if (filterStatus) {
                        ps.setString(idx++, st);
                    }
                    if (filterQuery) {
                        String pattern = "%" + q + "%";
                        ps.setString(idx++, pattern);
                        ps.setString(idx++, pattern);
                    }
                    ps.setInt(idx++, limit);
                    ps.setInt(idx, offset);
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

    @Override
    public Models.OverviewStats getOverviewStats() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<Models.OverviewStats>() {
            @Override
            public Models.OverviewStats execute(Connection conn) throws SQLException {
                int total = 0;
                int active = 0;
                int inactive = 0;
                int banned = 0;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT LOWER(status) AS st, COUNT(*) AS cnt FROM users GROUP BY LOWER(status)");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String st = rs.getString("st");
                        int cnt = rs.getInt("cnt");
                        total += cnt;
                        if ("active".equals(st)) {
                            active += cnt;
                        } else if ("banned".equals(st)) {
                            banned += cnt;
                        } else {
                            inactive += cnt;
                        }
                    }
                }
                int shopCount = querySingleInt(conn, "SELECT COUNT(*) FROM shop_items");
                int couponCount = querySingleInt(conn, "SELECT COUNT(*) FROM coupons");
                int pendingCount = querySingleInt(conn, "SELECT COUNT(*) FROM pending_deliveries");
                return new Models.OverviewStats(total, active, inactive, banned, shopCount, couponCount, pendingCount);
            }
        });
    }

    private static int querySingleInt(Connection conn, String sql) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override
    public boolean updateUserStatus(final String trimmedName, final String nameKey, final String offlineUuid,
                                    final String safeStatus, final boolean canAutoCreateActive,
                                    final long now, final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                Models.UserProfile existing = findUserByNameKeyTx(conn, nameKey);
                if (existing == null) {
                    if (canAutoCreateActive) {
                        long id = insertUserTx(conn, trimmedName, nameKey, offlineUuid, "", "active", nowIso, now);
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

    @Override
    public boolean deleteUser(final String nameKey) throws SQLException {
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

    @Override
    public Models.UserProfile adjustPoints(final String nameKey, final int delta,
                                           final boolean absolute, final long now) throws SQLException {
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

    // ==================== 每日签到 ====================

    @Override
    public Models.SignInResult signIn(final String trimmedName, final String nameKey, final String offlineUuid,
                                      final boolean validUsername, final String todayStr, final String yesterdayStr,
                                      final int basePoints, final int streakBonusPerDay, final int maxStreakBonus,
                                      final long now, final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.SignInResult>() {
            @Override
            public Models.SignInResult execute(Connection conn) throws SQLException {
                Models.UserProfile user = findUserByNameKeyTx(conn, nameKey);
                if (user == null) {
                    if (!validUsername) {
                        return new Models.SignInResult(false, "玩家账户不存在。", 0, 0, 0, 0, todayStr);
                    }
                    long id = insertUserTx(conn, trimmedName, nameKey, offlineUuid, "", "active", nowIso, now);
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
                long rawBonus = Math.max(0L, (long) (nextConsecutive - 1)) * (long) streakBonusPerDay;
                int bonus = (int) Math.min((long) maxStreakBonus, rawBonus);
                int earned = (int) Math.min(Integer.MAX_VALUE, (long) basePoints + (long) bonus);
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

    @Override
    public List<String> getSignHistory(final String nameKey, final int limit) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<List<String>>() {
            @Override
            public List<String> execute(Connection conn) throws SQLException {
                List<String> dates = new ArrayList<>();
                String sql = "SELECT h.sign_date FROM sign_history h "
                        + "JOIN users u ON u.id = h.user_id "
                        + "WHERE u.name_key = ? ORDER BY h.sign_date DESC LIMIT ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, nameKey);
                    ps.setInt(2, limit);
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

    @Override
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

    @Override
    public Models.ShopItem addShopItem(final String id, final String name, final String itemId, final int amount,
                                       final int points, final Integer stock, final String description,
                                       final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.ShopItem>() {
            @Override
            public Models.ShopItem execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO shop_items(id, name, item_id, amount, points, stock, description, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, id);
                    ps.setString(2, name);
                    ps.setString(3, itemId);
                    ps.setInt(4, amount);
                    ps.setInt(5, points);
                    if (stock == null) {
                        ps.setNull(6, Types.INTEGER);
                    } else {
                        ps.setInt(6, stock);
                    }
                    ps.setString(7, description);
                    ps.setString(8, nowIso);
                    ps.setString(9, nowIso);
                    ps.executeUpdate();
                }
                return new Models.ShopItem(id, name, itemId, amount, points, stock, description, nowIso);
            }
        });
    }

    @Override
    public Models.ShopItem updateShopItem(final String id, final String name, final String itemId, final int amount,
                                          final int points, final Integer stock, final String description,
                                          final String nowIso) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.ShopItem>() {
            @Override
            public Models.ShopItem execute(Connection conn) throws SQLException {
                String createdAt = null;
                try (PreparedStatement ps = conn.prepareStatement("SELECT created_at FROM shop_items WHERE id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            createdAt = rs.getString("created_at");
                        }
                    }
                }
                if (createdAt == null) {
                    return null;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE shop_items SET name = ?, item_id = ?, amount = ?, points = ?, stock = ?, description = ?, updated_at = ? WHERE id = ?")) {
                    ps.setString(1, name);
                    ps.setString(2, itemId);
                    ps.setInt(3, amount);
                    ps.setInt(4, points);
                    if (stock == null) {
                        ps.setNull(5, Types.INTEGER);
                    } else {
                        ps.setInt(5, stock);
                    }
                    ps.setString(6, description);
                    ps.setString(7, nowIso);
                    ps.setString(8, id);
                    if (ps.executeUpdate() <= 0) {
                        return null;
                    }
                }
                return new Models.ShopItem(id, name, itemId, amount, points, stock, description, createdAt);
            }
        });
    }

    @Override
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

    @Override
    public Models.PurchaseResult purchaseShopItem(final String nameKey, final String shopItemId,
                                                  final long now, final String nowIso) throws SQLException {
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
                        ps.setString(1, nowIso);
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

    @Override
    public Models.CouponRecord createCoupon(final String code, final String type, final String designatedPlayer,
                                            final String expiresIso, final boolean oneTimeUse, final String createdIso,
                                            final long now, final List<Models.CouponReward> rewards) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Models.CouponRecord>() {
            @Override
            public Models.CouponRecord execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO coupons(code, type, designated_player, expires_at, one_time_use, used, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, 0, ?, ?)")) {
                    ps.setString(1, code);
                    ps.setString(2, type);
                    if (designatedPlayer == null) {
                        ps.setNull(3, Types.VARCHAR);
                    } else {
                        ps.setString(3, designatedPlayer);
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
                return new Models.CouponRecord(code, type, designatedPlayer, expiresIso, oneTimeUse, false, createdIso, rewards);
            }
        });
    }

    @Override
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

    @Override
    public List<Models.CouponRecord> listCouponsPage(final int limit, final int offset) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<List<Models.CouponRecord>>() {
            @Override
            public List<Models.CouponRecord> execute(Connection conn) throws SQLException {
                List<Models.CouponRecord> list = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT code, type, designated_player, expires_at, one_time_use, used, created_at "
                                + "FROM coupons ORDER BY updated_at DESC LIMIT ? OFFSET ?")) {
                    ps.setInt(1, limit);
                    ps.setInt(2, offset);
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

    @Override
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

    @Override
    public Models.RedeemResult redeemCoupon(final String trimmedUsername, final String nameKey,
                                            final String code, final long now) throws SQLException {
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
                    ps.setString(3, trimmedUsername);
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
                long deliveryId = enqueueDeliveryTx(conn, nameKey, trimmedUsername, "兑换码: " + actualCode, rewards, now);
                return new Models.RedeemResult(true, "兑换成功！", deliveryId, rewards);
            }
        });
    }

    // ==================== 待发货防丢账本 ====================

    @Override
    public List<Models.PendingDelivery> getPendingDeliveries(final String nameKey) throws SQLException {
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

    @Override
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

    @Override
    public void addOnlineTime(final String nameKey, final long deltaMs, final long now) throws SQLException {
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

    @Override
    public List<Models.LeaderboardEntry> getLeaderboard(final boolean byTime, final int limit) throws SQLException {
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
                    ps.setInt(1, limit);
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

    @Override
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

    @Override
    public void setAdminAccount(final String username, final String passwordHash, final long now) throws SQLException {
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM admin_users")) {
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO admin_users(username, password_hash, updated_at) VALUES(?, ?, ?)")) {
                    ps.setString(1, username);
                    ps.setString(2, passwordHash);
                    ps.setLong(3, now);
                    ps.executeUpdate();
                }
                return null;
            }
        });
    }

    @Override
    public String findAdminPasswordHash(final String username) throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<String>() {
            @Override
            public String execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT password_hash FROM admin_users WHERE username = ?")) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return rs.getString(1);
                        }
                    }
                }
                return null;
            }
        });
    }

    @Override
    public boolean updateAdminPasswordCas(final String username, final String expectedOldHash,
                                          final String nextHash, final long now) throws SQLException {
        return db.inTransaction(new DatabaseManager.SqlCallback<Boolean>() {
            @Override
            public Boolean execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE admin_users SET password_hash = ?, updated_at = ? WHERE username = ? AND password_hash = ?")) {
                    ps.setString(1, nextHash);
                    ps.setLong(2, now);
                    ps.setString(3, username);
                    ps.setString(4, expectedOldHash);
                    return ps.executeUpdate() > 0;
                }
            }
        });
    }

    // ==================== 迁移与生命周期 ====================

    @Override
    public StorageSnapshot exportSnapshot() throws SQLException {
        return db.withConnection(new DatabaseManager.SqlCallback<StorageSnapshot>() {
            @Override
            public StorageSnapshot execute(Connection conn) throws SQLException {
                Map<Long, List<StorageSnapshot.SignHistoryRecord>> historyByUser = new LinkedHashMap<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT user_id, sign_date, signed_at FROM sign_history ORDER BY user_id ASC, sign_date DESC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long uid = rs.getLong("user_id");
                        List<StorageSnapshot.SignHistoryRecord> list = historyByUser.get(uid);
                        if (list == null) {
                            list = new ArrayList<>();
                            historyByUser.put(uid, list);
                        }
                        list.add(new StorageSnapshot.SignHistoryRecord(
                                rs.getString("sign_date"),
                                rs.getLong("signed_at")));
                    }
                }

                List<StorageSnapshot.UserRecord> users = new ArrayList<>();
                String userSql = "SELECT u.id, u.name, u.name_key, u.uuid, u.password_hash, u.status, u.join_date, "
                        + "u.online_time_ms, u.last_login, u.authorized_until, u.created_at, u.updated_at, "
                        + "COALESCE(s.total_days, 0) AS total_days, COALESCE(s.consecutive_days, 0) AS consecutive_days, "
                        + "s.last_sign, COALESCE(s.points, 0) AS points, COALESCE(s.updated_at, u.updated_at) AS sign_updated_at "
                        + "FROM users u LEFT JOIN sign_accounts s ON s.user_id = u.id ORDER BY u.id ASC";
                try (PreparedStatement ps = conn.prepareStatement(userSql);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long uid = rs.getLong("id");
                        users.add(new StorageSnapshot.UserRecord(
                                uid,
                                rs.getString("name"),
                                rs.getString("name_key"),
                                rs.getString("uuid"),
                                rs.getString("password_hash"),
                                rs.getString("status"),
                                rs.getString("join_date"),
                                rs.getLong("online_time_ms"),
                                rs.getString("last_login"),
                                rs.getLong("authorized_until"),
                                rs.getLong("created_at"),
                                rs.getLong("updated_at"),
                                rs.getInt("total_days"),
                                rs.getInt("consecutive_days"),
                                rs.getString("last_sign"),
                                rs.getInt("points"),
                                rs.getLong("sign_updated_at"),
                                historyByUser.get(uid)
                        ));
                    }
                }

                List<StorageSnapshot.ShopItemRecord> shopItems = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, name, item_id, amount, points, stock, description, created_at, updated_at "
                                + "FROM shop_items ORDER BY created_at DESC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object stockObj = rs.getObject("stock");
                        Integer stock = stockObj == null ? null : rs.getInt("stock");
                        shopItems.add(new StorageSnapshot.ShopItemRecord(
                                rs.getString("id"),
                                rs.getString("name"),
                                rs.getString("item_id"),
                                rs.getInt("amount"),
                                rs.getInt("points"),
                                stock,
                                rs.getString("description"),
                                rs.getString("created_at"),
                                rs.getString("updated_at")
                        ));
                    }
                }

                Map<String, List<Models.CouponReward>> itemsByCoupon = new LinkedHashMap<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT coupon_code, item_id, amount FROM coupon_items ORDER BY coupon_code ASC, position ASC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String code = rs.getString("coupon_code");
                        List<Models.CouponReward> list = itemsByCoupon.get(code);
                        if (list == null) {
                            list = new ArrayList<>();
                            itemsByCoupon.put(code, list);
                        }
                        list.add(new Models.CouponReward(rs.getString("item_id"), rs.getInt("amount")));
                    }
                }

                Map<String, List<StorageSnapshot.CouponUsageRecord>> usagesByCoupon = new LinkedHashMap<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT coupon_code, username_key, username, used_at FROM coupon_usages ORDER BY coupon_code ASC, used_at ASC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String code = rs.getString("coupon_code");
                        List<StorageSnapshot.CouponUsageRecord> list = usagesByCoupon.get(code);
                        if (list == null) {
                            list = new ArrayList<>();
                            usagesByCoupon.put(code, list);
                        }
                        list.add(new StorageSnapshot.CouponUsageRecord(
                                rs.getString("username_key"),
                                rs.getString("username"),
                                rs.getLong("used_at")));
                    }
                }

                List<StorageSnapshot.CouponFullRecord> coupons = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT code, type, designated_player, expires_at, one_time_use, used, created_at, updated_at "
                                + "FROM coupons ORDER BY updated_at DESC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String code = rs.getString("code");
                        coupons.add(new StorageSnapshot.CouponFullRecord(
                                code,
                                rs.getString("type"),
                                rs.getString("designated_player"),
                                rs.getString("expires_at"),
                                rs.getInt("one_time_use") == 1,
                                rs.getInt("used") == 1,
                                rs.getString("created_at"),
                                rs.getLong("updated_at"),
                                itemsByCoupon.get(code),
                                usagesByCoupon.get(code)
                        ));
                    }
                }

                List<StorageSnapshot.PendingDeliveryRecord> deliveries = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT id, player_name_key, player_name, source_label, items_json, created_at "
                                + "FROM pending_deliveries ORDER BY id ASC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        deliveries.add(new StorageSnapshot.PendingDeliveryRecord(
                                rs.getLong("id"),
                                rs.getString("player_name_key"),
                                rs.getString("player_name"),
                                rs.getString("source_label"),
                                deserializeRewards(rs.getString("items_json")),
                                rs.getLong("created_at")
                        ));
                    }
                }

                List<StorageSnapshot.AdminUserRecord> admins = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT username, password_hash, updated_at FROM admin_users ORDER BY username ASC");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        admins.add(new StorageSnapshot.AdminUserRecord(
                                rs.getString("username"),
                                rs.getString("password_hash"),
                                rs.getLong("updated_at")
                        ));
                    }
                }

                return new StorageSnapshot(users, shopItems, coupons, deliveries, admins);
            }
        });
    }

    @Override
    public void importSnapshot(final StorageSnapshot snapshot) throws SQLException {
        if (snapshot == null) {
            return;
        }
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("DELETE FROM sign_history");
                    st.executeUpdate("DELETE FROM sign_accounts");
                    st.executeUpdate("DELETE FROM users");
                    st.executeUpdate("DELETE FROM shop_items");
                    st.executeUpdate("DELETE FROM coupon_items");
                    st.executeUpdate("DELETE FROM coupon_usages");
                    st.executeUpdate("DELETE FROM coupons");
                    st.executeUpdate("DELETE FROM pending_deliveries");
                    st.executeUpdate("DELETE FROM admin_users");
                }

                try (PreparedStatement psUser = conn.prepareStatement(
                        "INSERT INTO users(id, name, name_key, uuid, password_hash, status, join_date, online_time_ms, last_login, authorized_until, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
                     PreparedStatement psSign = conn.prepareStatement(
                             "INSERT INTO sign_accounts(user_id, total_days, consecutive_days, last_sign, points, updated_at) "
                                     + "VALUES(?, ?, ?, ?, ?, ?)");
                     PreparedStatement psHist = conn.prepareStatement(
                             "INSERT OR IGNORE INTO sign_history(user_id, sign_date, signed_at) VALUES(?, ?, ?)")) {
                    for (StorageSnapshot.UserRecord u : snapshot.users) {
                        psUser.setLong(1, u.id);
                        psUser.setString(2, u.name);
                        psUser.setString(3, u.nameKey);
                        psUser.setString(4, u.uuid);
                        psUser.setString(5, u.passwordHash);
                        psUser.setString(6, u.status);
                        psUser.setString(7, u.joinDate);
                        psUser.setLong(8, u.onlineTimeMs);
                        if (u.lastLogin == null) {
                            psUser.setNull(9, Types.VARCHAR);
                        } else {
                            psUser.setString(9, u.lastLogin);
                        }
                        psUser.setLong(10, u.authorizedUntil);
                        psUser.setLong(11, u.createdAt);
                        psUser.setLong(12, u.updatedAt);
                        psUser.executeUpdate();

                        psSign.setLong(1, u.id);
                        psSign.setInt(2, u.totalDays);
                        psSign.setInt(3, u.consecutiveDays);
                        if (u.lastSign == null) {
                            psSign.setNull(4, Types.VARCHAR);
                        } else {
                            psSign.setString(4, u.lastSign);
                        }
                        psSign.setInt(5, u.points);
                        psSign.setLong(6, u.signUpdatedAt);
                        psSign.executeUpdate();

                        for (StorageSnapshot.SignHistoryRecord h : u.signHistory) {
                            psHist.setLong(1, u.id);
                            psHist.setString(2, h.signDate);
                            psHist.setLong(3, h.signedAt);
                            psHist.addBatch();
                        }
                    }
                    psHist.executeBatch();
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO shop_items(id, name, item_id, amount, points, stock, description, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (StorageSnapshot.ShopItemRecord item : snapshot.shopItems) {
                        ps.setString(1, item.id);
                        ps.setString(2, item.name);
                        ps.setString(3, item.itemId);
                        ps.setInt(4, item.amount);
                        ps.setInt(5, item.points);
                        if (item.stock == null) {
                            ps.setNull(6, Types.INTEGER);
                        } else {
                            ps.setInt(6, item.stock);
                        }
                        ps.setString(7, item.description);
                        ps.setString(8, item.createdAt);
                        ps.setString(9, item.updatedAt);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement psCoupon = conn.prepareStatement(
                        "INSERT INTO coupons(code, type, designated_player, expires_at, one_time_use, used, created_at, updated_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?)");
                     PreparedStatement psItem = conn.prepareStatement(
                             "INSERT INTO coupon_items(coupon_code, position, item_id, amount) VALUES(?, ?, ?, ?)");
                     PreparedStatement psUsage = conn.prepareStatement(
                             "INSERT INTO coupon_usages(coupon_code, username_key, username, used_at) VALUES(?, ?, ?, ?)")) {
                    for (StorageSnapshot.CouponFullRecord c : snapshot.coupons) {
                        psCoupon.setString(1, c.code);
                        psCoupon.setString(2, c.type);
                        if (c.designatedPlayer == null || c.designatedPlayer.isEmpty()) {
                            psCoupon.setNull(3, Types.VARCHAR);
                        } else {
                            psCoupon.setString(3, c.designatedPlayer);
                        }
                        psCoupon.setString(4, c.expiresAt);
                        psCoupon.setInt(5, c.oneTimeUse ? 1 : 0);
                        psCoupon.setInt(6, c.used ? 1 : 0);
                        psCoupon.setString(7, c.createdAt);
                        psCoupon.setLong(8, c.updatedAt);
                        psCoupon.executeUpdate();

                        for (int i = 0; i < c.items.size(); i++) {
                            Models.CouponReward r = c.items.get(i);
                            psItem.setString(1, c.code);
                            psItem.setInt(2, i);
                            psItem.setString(3, r.itemId);
                            psItem.setInt(4, r.amount);
                            psItem.addBatch();
                        }
                        for (StorageSnapshot.CouponUsageRecord u : c.usages) {
                            psUsage.setString(1, c.code);
                            psUsage.setString(2, u.usernameKey);
                            psUsage.setString(3, u.username);
                            psUsage.setLong(4, u.usedAt);
                            psUsage.addBatch();
                        }
                    }
                    psItem.executeBatch();
                    psUsage.executeBatch();
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO pending_deliveries(id, player_name_key, player_name, source_label, items_json, created_at) "
                                + "VALUES(?, ?, ?, ?, ?, ?)")) {
                    for (StorageSnapshot.PendingDeliveryRecord d : snapshot.pendingDeliveries) {
                        ps.setLong(1, d.id);
                        ps.setString(2, d.playerNameKey);
                        ps.setString(3, d.playerName);
                        ps.setString(4, d.sourceLabel);
                        ps.setString(5, serializeRewards(d.items));
                        ps.setLong(6, d.createdAt);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO admin_users(username, password_hash, updated_at) VALUES(?, ?, ?)")) {
                    for (StorageSnapshot.AdminUserRecord a : snapshot.adminUsers) {
                        ps.setString(1, a.username);
                        ps.setString(2, a.passwordHash);
                        ps.setLong(3, a.updatedAt);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                return null;
            }
        });
    }

    @Override
    public void flush() throws SQLException {
        // SQLite 每次事务提交即持久化
    }

    @Override
    public void close() {
        db.close();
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
}

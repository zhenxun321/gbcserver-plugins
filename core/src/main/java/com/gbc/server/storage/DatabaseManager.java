package com.gbc.server.storage;

import java.io.File;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * 轻量级 SQLite 存储管理器（WAL 模式 + 单锁串行化保护，适配高并发异步任务与内嵌 Web）。
 * 支持服务端内置 org.sqlite.JDBC 或由 SqliteDriverLoader 加载的外置 Driver。
 */
public final class DatabaseManager {
    private final String jdbcUrl;
    private final String location;
    private final Driver externalDriver;
    private final Object dbLock = new Object();
    private Connection connection;
    private volatile boolean closed = false;

    public DatabaseManager(File dbFile) throws SQLException {
        this(dbFile, null);
    }

    public DatabaseManager(File dbFile, Driver externalDriver) throws SQLException {
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        this.location = dbFile.getAbsolutePath();
        this.jdbcUrl = "jdbc:sqlite:" + this.location;
        this.externalDriver = externalDriver;
        init();
    }

    public DatabaseManager(String jdbcUrl) throws SQLException {
        this(jdbcUrl, null);
    }

    public DatabaseManager(String jdbcUrl, Driver externalDriver) throws SQLException {
        this.jdbcUrl = jdbcUrl;
        this.location = jdbcUrl;
        this.externalDriver = externalDriver;
        init();
    }

    public String getLocation() {
        return location;
    }

    private void init() throws SQLException {
        if (externalDriver == null) {
            try {
                Class.forName("org.sqlite.JDBC");
            } catch (ClassNotFoundException ex) {
                throw new SQLException("未找到 SQLite JDBC 驱动 (org.sqlite.JDBC)", ex);
            }
        }
        synchronized (dbLock) {
            this.connection = openRawConnection();
            configurePragmas(this.connection);
            applySchema(this.connection);
        }
    }

    private Connection openRawConnection() throws SQLException {
        if (externalDriver != null) {
            Connection conn = externalDriver.connect(jdbcUrl, new Properties());
            if (conn == null) {
                throw new SQLException("SQLite 驱动拒绝处理连接地址: " + jdbcUrl);
            }
            return conn;
        }
        return DriverManager.getConnection(jdbcUrl);
    }

    private void configurePragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON;");
            st.execute("PRAGMA busy_timeout = 5000;");
            if (!jdbcUrl.contains(":memory:")) {
                st.execute("PRAGMA journal_mode = WAL;");
                st.execute("PRAGMA synchronous = NORMAL;");
            }
        }
    }

    private void applySchema(Connection conn) throws SQLException {
        String[] ddl = new String[] {
                "CREATE TABLE IF NOT EXISTS users ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "name TEXT NOT NULL,"
                        + "name_key TEXT NOT NULL UNIQUE,"
                        + "uuid TEXT NOT NULL UNIQUE,"
                        + "password_hash TEXT NOT NULL DEFAULT '',"
                        + "status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'inactive', 'banned')),"
                        + "join_date TEXT NOT NULL,"
                        + "online_time_ms INTEGER NOT NULL DEFAULT 0 CHECK (online_time_ms >= 0),"
                        + "last_login TEXT,"
                        + "authorized_until INTEGER NOT NULL DEFAULT 0,"
                        + "created_at INTEGER NOT NULL,"
                        + "updated_at INTEGER NOT NULL"
                        + ");",
                "CREATE INDEX IF NOT EXISTS idx_users_status_online ON users(status, online_time_ms DESC);",
                "CREATE TABLE IF NOT EXISTS sign_accounts ("
                        + "user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,"
                        + "total_days INTEGER NOT NULL DEFAULT 0 CHECK (total_days >= 0),"
                        + "consecutive_days INTEGER NOT NULL DEFAULT 0 CHECK (consecutive_days >= 0),"
                        + "last_sign TEXT,"
                        + "points INTEGER NOT NULL DEFAULT 0 CHECK (points >= 0),"
                        + "updated_at INTEGER NOT NULL"
                        + ");",
                "CREATE INDEX IF NOT EXISTS idx_sign_accounts_points ON sign_accounts(points DESC);",
                "CREATE TABLE IF NOT EXISTS sign_history ("
                        + "user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,"
                        + "sign_date TEXT NOT NULL,"
                        + "signed_at INTEGER NOT NULL,"
                        + "PRIMARY KEY (user_id, sign_date)"
                        + ");",
                "CREATE TABLE IF NOT EXISTS shop_items ("
                        + "id TEXT PRIMARY KEY,"
                        + "name TEXT NOT NULL,"
                        + "item_id TEXT NOT NULL,"
                        + "amount INTEGER NOT NULL CHECK (amount >= 1),"
                        + "points INTEGER NOT NULL CHECK (points >= 0),"
                        + "stock INTEGER CHECK (stock IS NULL OR stock >= 0),"
                        + "description TEXT NOT NULL DEFAULT '',"
                        + "created_at TEXT NOT NULL,"
                        + "updated_at TEXT NOT NULL"
                        + ");",
                "CREATE TABLE IF NOT EXISTS coupons ("
                        + "code TEXT PRIMARY KEY COLLATE NOCASE,"
                        + "type TEXT NOT NULL CHECK (type IN ('item', 'bundle')),"
                        + "designated_player TEXT,"
                        + "expires_at TEXT NOT NULL,"
                        + "one_time_use INTEGER NOT NULL CHECK (one_time_use IN (0, 1)),"
                        + "used INTEGER NOT NULL DEFAULT 0 CHECK (used IN (0, 1)),"
                        + "created_at TEXT NOT NULL,"
                        + "updated_at INTEGER NOT NULL"
                        + ");",
                "CREATE TABLE IF NOT EXISTS coupon_items ("
                        + "coupon_code TEXT NOT NULL REFERENCES coupons(code) ON DELETE CASCADE,"
                        + "position INTEGER NOT NULL,"
                        + "item_id TEXT NOT NULL,"
                        + "amount INTEGER NOT NULL CHECK (amount >= 1),"
                        + "PRIMARY KEY (coupon_code, position)"
                        + ");",
                "CREATE TABLE IF NOT EXISTS coupon_usages ("
                        + "coupon_code TEXT NOT NULL REFERENCES coupons(code) ON DELETE CASCADE,"
                        + "username_key TEXT NOT NULL,"
                        + "username TEXT NOT NULL,"
                        + "used_at INTEGER NOT NULL,"
                        + "PRIMARY KEY (coupon_code, username_key)"
                        + ");",
                "CREATE TABLE IF NOT EXISTS pending_deliveries ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "player_name_key TEXT NOT NULL,"
                        + "player_name TEXT NOT NULL,"
                        + "source_label TEXT NOT NULL,"
                        + "items_json TEXT NOT NULL,"
                        + "created_at INTEGER NOT NULL"
                        + ");",
                "CREATE INDEX IF NOT EXISTS idx_pending_deliveries_player ON pending_deliveries(player_name_key);",
                "CREATE TABLE IF NOT EXISTS admin_users ("
                        + "username TEXT PRIMARY KEY,"
                        + "password_hash TEXT NOT NULL,"
                        + "updated_at INTEGER NOT NULL"
                        + ");"
        };
        try (Statement st = conn.createStatement()) {
            for (String sql : ddl) {
                st.execute(sql);
            }
        }
    }

    public interface SqlCallback<T> {
        T execute(Connection conn) throws SQLException;
    }

    public <T> T withConnection(SqlCallback<T> callback) throws SQLException {
        synchronized (dbLock) {
            ensureOpen();
            return callback.execute(connection);
        }
    }

    public <T> T inTransaction(SqlCallback<T> callback) throws SQLException {
        synchronized (dbLock) {
            ensureOpen();
            boolean prevAuto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                T result = callback.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                }
                throw ex;
            } finally {
                try {
                    connection.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("数据库已关闭");
        }
        if (connection == null || connection.isClosed()) {
            connection = openRawConnection();
            configurePragmas(connection);
        }
    }

    public void close() {
        synchronized (dbLock) {
            closed = true;
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
                connection = null;
            }
        }
    }
}

package com.gbc.server.config;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 插件运行时配置快照，支持 /gbc admin reload 与 Web 管理端在线热更新。
 * 轻量便携版默认仅启用白名单（web_auth）与内嵌 Web，其他扩展模块默认关闭。
 */
public final class PluginSettings {
    public enum WhitelistMode {
        OFF,
        STATIC,
        WEB_AUTH;

        public static WhitelistMode parse(String raw) {
            if (raw == null) {
                return WEB_AUTH;
            }
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if ("off".equals(v) || "disabled".equals(v) || "none".equals(v)) {
                return OFF;
            }
            if ("static".equals(v)) {
                return STATIC;
            }
            return WEB_AUTH;
        }
    }

    public enum DatabaseType {
        JSON,
        SQLITE;

        public static DatabaseType parse(String raw) {
            if (raw == null) {
                return JSON;
            }
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if ("sqlite".equals(v) || "sqlite3".equals(v)) {
                return SQLITE;
            }
            return JSON;
        }

        public String configValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public final String serverName;
    public final DatabaseType databaseType;
    public final boolean databaseTypeExplicit;
    public final String databaseJsonDir;
    public final String databaseFilename;
    public final String sqliteDriverDir;
    public final boolean sqliteAutoDownload;
    public final String sqliteDriverUrl;

    public final WhitelistMode whitelistMode;
    public final long webAuthWindowMs;
    public final boolean autoCreateUserOnJoin;
    public final String floodgatePrefix;

    public final boolean signInEnabled;
    public final int signTimezoneOffsetHours;
    public final int signBasePoints;
    public final int signStreakBonusPerDay;
    public final int signMaxStreakBonus;

    public final boolean shopEnabled;
    public final int maxItemAmount;
    public final boolean couponEnabled;
    public final boolean leaderboardEnabled;

    public final int playtimeFlushIntervalSeconds;

    public final boolean webEnabled;
    public final String webBindHost;
    public final int webPort;
    public final String webAdminPath;
    public final boolean webAllowRegistration;
    public final boolean webRequireActivation;
    public final long webPlayerSessionMs;
    public final long webAdminSessionMs;
    public final boolean webTrustProxyHeaders;
    public final int webMaxFailedAttempts;
    public final long webLockoutMs;

    public final boolean announcementEnabled;
    public final String announcementLevel;
    public final String announcementTitle;
    public final String announcementContent;

    private PluginSettings(
            String serverName,
            DatabaseType databaseType,
            boolean databaseTypeExplicit,
            String databaseJsonDir,
            String databaseFilename,
            String sqliteDriverDir,
            boolean sqliteAutoDownload,
            String sqliteDriverUrl,
            WhitelistMode whitelistMode,
            long webAuthWindowMs,
            boolean autoCreateUserOnJoin,
            String floodgatePrefix,
            boolean signInEnabled,
            int signTimezoneOffsetHours,
            int signBasePoints,
            int signStreakBonusPerDay,
            int signMaxStreakBonus,
            boolean shopEnabled,
            int maxItemAmount,
            boolean couponEnabled,
            boolean leaderboardEnabled,
            int playtimeFlushIntervalSeconds,
            boolean webEnabled,
            String webBindHost,
            int webPort,
            String webAdminPath,
            boolean webAllowRegistration,
            boolean webRequireActivation,
            long webPlayerSessionMs,
            long webAdminSessionMs,
            boolean webTrustProxyHeaders,
            int webMaxFailedAttempts,
            long webLockoutMs,
            boolean announcementEnabled,
            String announcementLevel,
            String announcementTitle,
            String announcementContent
    ) {
        this.serverName = serverName;
        this.databaseType = databaseType;
        this.databaseTypeExplicit = databaseTypeExplicit;
        this.databaseJsonDir = databaseJsonDir;
        this.databaseFilename = databaseFilename;
        this.sqliteDriverDir = sqliteDriverDir;
        this.sqliteAutoDownload = sqliteAutoDownload;
        this.sqliteDriverUrl = sqliteDriverUrl;
        this.whitelistMode = whitelistMode;
        this.webAuthWindowMs = webAuthWindowMs;
        this.autoCreateUserOnJoin = autoCreateUserOnJoin;
        this.floodgatePrefix = floodgatePrefix;
        this.signInEnabled = signInEnabled;
        this.signTimezoneOffsetHours = signTimezoneOffsetHours;
        this.signBasePoints = signBasePoints;
        this.signStreakBonusPerDay = signStreakBonusPerDay;
        this.signMaxStreakBonus = signMaxStreakBonus;
        this.shopEnabled = shopEnabled;
        this.maxItemAmount = maxItemAmount;
        this.couponEnabled = couponEnabled;
        this.leaderboardEnabled = leaderboardEnabled;
        this.playtimeFlushIntervalSeconds = playtimeFlushIntervalSeconds;
        this.webEnabled = webEnabled;
        this.webBindHost = webBindHost;
        this.webPort = webPort;
        this.webAdminPath = webAdminPath;
        this.webAllowRegistration = webAllowRegistration;
        this.webRequireActivation = webRequireActivation;
        this.webPlayerSessionMs = webPlayerSessionMs;
        this.webAdminSessionMs = webAdminSessionMs;
        this.webTrustProxyHeaders = webTrustProxyHeaders;
        this.webMaxFailedAttempts = webMaxFailedAttempts;
        this.webLockoutMs = webLockoutMs;
        this.announcementEnabled = announcementEnabled;
        this.announcementLevel = announcementLevel;
        this.announcementTitle = announcementTitle;
        this.announcementContent = announcementContent;
    }

    public static PluginSettings fromConfig(ConfigStore config) {
        String serverName = safeString(config.getString("server-name"), "GBC Minecraft Server");
        boolean dbTypeExplicit = config.isSet("database.type");
        DatabaseType dbType = DatabaseType.parse(config.getString("database.type", "json"));
        String jsonDir = sanitizeRelativePath(config.getString("database.json-dir"), "data");
        String dbFile = sanitizeRelativePath(config.getString("database.filename"), "gbcserver.db");
        String sqliteDriverDir = sanitizeRelativePath(config.getString("database.sqlite.driver-dir"), "libs");
        boolean sqliteAutoDownload = config.getBoolean("database.sqlite.auto-download", false);
        String sqliteDriverUrl = config.getString("database.sqlite.driver-url", "");
        sqliteDriverUrl = sqliteDriverUrl == null ? "" : sqliteDriverUrl.trim();

        WhitelistMode whitelistMode = WhitelistMode.parse(config.getString("whitelist.mode", "web_auth"));
        long authMinutes = clampLong(config.getLong("whitelist.web-auth-window-minutes", 30L), 1L, 1440L);
        boolean autoCreate = config.getBoolean("whitelist.auto-create-user-on-join", false);
        String floodgatePrefix = sanitizeFloodgatePrefix(config.getString("whitelist.floodgate-prefix", ""));

        boolean signInEnabled = config.getBoolean("signin.enabled", false);
        int tzOffset = clampInt(config.getInt("signin.timezone-offset-hours", 8), -12, 14);
        int basePoints = Math.max(0, config.getInt("signin.base-points", 10));
        int streakBonus = Math.max(0, config.getInt("signin.streak-bonus-per-day", 2));
        int maxStreakBonus = Math.max(0, config.getInt("signin.max-streak-bonus", 20));

        boolean shopEnabled = config.getBoolean("shop.enabled", false);
        int maxItemAmount = clampInt(config.getInt("shop.max-item-amount", 2304), 1, 100000);
        boolean couponEnabled = config.getBoolean("coupon.enabled", false);
        boolean leaderboardEnabled = config.getBoolean("leaderboard.enabled", false);

        int flushSeconds = clampInt(config.getInt("playtime.flush-interval-seconds", 60), 15, 600);

        boolean webEnabled = config.getBoolean("web.enabled", true);
        String bindHost = safeString(config.getString("web.bind-host"), "127.0.0.1");
        int port = clampInt(config.getInt("web.port", 8080), 1, 65535);
        String adminPath = normalizeAdminPath(config.getString("web.admin-path", "/admin"));
        boolean allowReg = config.getBoolean("web.allow-registration", true);
        boolean requireActivation = config.getBoolean("web.require-activation", true);
        long playerSessHours = clampLong(config.getLong("web.player-session-hours", 168L), 1L, 24L * 90L);
        long adminSessHours = clampLong(config.getLong("web.admin-session-hours", 12L), 1L, 24L * 30L);
        boolean trustProxy = config.getBoolean("web.trust-proxy-headers", false);
        int maxFailed = clampInt(config.getInt("web.security.max-failed-attempts", 8), 3, 100);
        long lockoutMins = clampLong(config.getLong("web.security.lockout-minutes", 10L), 1L, 1440L);

        boolean announcementEnabled = config.getBoolean("announcement.enabled", false);
        String announcementLevel = normalizeAnnouncementLevel(config.getString("announcement.level", "info"));
        String announcementTitle = safeString(config.getString("announcement.title"), "系统公告");
        String announcementContent = config.getString("announcement.content", "");
        announcementContent = announcementContent == null ? "" : announcementContent.trim();

        return new PluginSettings(
                serverName,
                dbType,
                dbTypeExplicit,
                jsonDir,
                dbFile,
                sqliteDriverDir,
                sqliteAutoDownload,
                sqliteDriverUrl,
                whitelistMode,
                authMinutes * 60_000L,
                autoCreate,
                floodgatePrefix,
                signInEnabled,
                tzOffset,
                basePoints,
                streakBonus,
                maxStreakBonus,
                shopEnabled,
                maxItemAmount,
                couponEnabled,
                leaderboardEnabled,
                flushSeconds,
                webEnabled,
                bindHost,
                port,
                adminPath,
                allowReg,
                requireActivation,
                playerSessHours * 3600_000L,
                adminSessHours * 3600_000L,
                trustProxy,
                maxFailed,
                lockoutMins * 60_000L,
                announcementEnabled,
                announcementLevel,
                announcementTitle,
                announcementContent
        );
    }

    public static PluginSettings defaultsForTest() {
        return new PluginSettings(
                "Test Server",
                DatabaseType.JSON,
                true,
                "data",
                "test.db",
                "libs",
                false,
                "",
                WhitelistMode.OFF,
                30L * 60_000L,
                true,
                "",
                true,
                8,
                10,
                2,
                20,
                true,
                2304,
                true,
                true,
                60,
                false,
                "127.0.0.1",
                8080,
                "/admin",
                true,
                true,
                168L * 3600_000L,
                12L * 3600_000L,
                false,
                8,
                10L * 60_000L,
                false,
                "info",
                "系统公告",
                ""
        );
    }

    public JSONObject toEditableJson() {
        JSONObject obj = new JSONObject();
        obj.put("serverName", serverName);
        obj.put("whitelistMode", whitelistMode.name().toLowerCase(Locale.ROOT));
        obj.put("webAuthWindowMinutes", webAuthWindowMs / 60_000L);
        obj.put("autoCreateUserOnJoin", autoCreateUserOnJoin);
        obj.put("floodgatePrefix", floodgatePrefix);
        obj.put("signInEnabled", signInEnabled);
        obj.put("signTimezoneOffsetHours", signTimezoneOffsetHours);
        obj.put("signBasePoints", signBasePoints);
        obj.put("signStreakBonusPerDay", signStreakBonusPerDay);
        obj.put("signMaxStreakBonus", signMaxStreakBonus);
        obj.put("shopEnabled", shopEnabled);
        obj.put("maxItemAmount", maxItemAmount);
        obj.put("couponEnabled", couponEnabled);
        obj.put("leaderboardEnabled", leaderboardEnabled);
        obj.put("allowRegistration", webAllowRegistration);
        obj.put("requireActivation", webRequireActivation);
        obj.put("announcementEnabled", announcementEnabled);
        obj.put("announcementLevel", announcementLevel);
        obj.put("announcementTitle", announcementTitle);
        obj.put("announcementContent", announcementContent);
        return obj;
    }

    public JSONObject toPublicConfigJson() {
        JSONObject obj = new JSONObject();
        obj.put("serverName", serverName);
        obj.put("whitelistMode", whitelistMode.name().toLowerCase(Locale.ROOT));
        obj.put("webAuthWindowMinutes", webAuthWindowMs / 60_000L);
        obj.put("floodgatePrefix", floodgatePrefix);
        obj.put("allowRegistration", webAllowRegistration);
        obj.put("requireActivation", webRequireActivation);
        obj.put("signInEnabled", signInEnabled);
        obj.put("shopEnabled", shopEnabled);
        obj.put("couponEnabled", couponEnabled);
        obj.put("leaderboardEnabled", leaderboardEnabled);
        JSONObject ann = new JSONObject();
        ann.put("enabled", announcementEnabled && !announcementContent.isEmpty());
        ann.put("level", announcementLevel);
        ann.put("title", announcementTitle);
        ann.put("content", announcementContent);
        obj.put("announcement", ann);
        return obj;
    }

    public static PluginSettings applyWebPatch(ConfigStore config, JSONObject patch) {
        if (patch.has("serverName")) {
            String name = safeString(patch.optString("serverName", ""), "GBC Minecraft Server");
            config.set("server-name", name);
        }
        if (patch.has("whitelistMode")) {
            WhitelistMode mode = WhitelistMode.parse(patch.optString("whitelistMode", "web_auth"));
            config.set("whitelist.mode", mode.name().toLowerCase(Locale.ROOT));
        }
        if (patch.has("webAuthWindowMinutes")) {
            config.set("whitelist.web-auth-window-minutes", clampLong(patch.optLong("webAuthWindowMinutes", 30L), 1L, 1440L));
        }
        if (patch.has("autoCreateUserOnJoin")) {
            config.set("whitelist.auto-create-user-on-join", patch.optBoolean("autoCreateUserOnJoin", false));
        }
        if (patch.has("floodgatePrefix")) {
            config.set("whitelist.floodgate-prefix", sanitizeFloodgatePrefix(patch.optString("floodgatePrefix", "")));
        }
        if (patch.has("signInEnabled")) {
            config.set("signin.enabled", patch.optBoolean("signInEnabled", false));
        }
        if (patch.has("signTimezoneOffsetHours")) {
            config.set("signin.timezone-offset-hours", clampInt(patch.optInt("signTimezoneOffsetHours", 8), -12, 14));
        }
        if (patch.has("signBasePoints")) {
            config.set("signin.base-points", Math.max(0, patch.optInt("signBasePoints", 10)));
        }
        if (patch.has("signStreakBonusPerDay")) {
            config.set("signin.streak-bonus-per-day", Math.max(0, patch.optInt("signStreakBonusPerDay", 2)));
        }
        if (patch.has("signMaxStreakBonus")) {
            config.set("signin.max-streak-bonus", Math.max(0, patch.optInt("signMaxStreakBonus", 20)));
        }
        if (patch.has("shopEnabled")) {
            config.set("shop.enabled", patch.optBoolean("shopEnabled", false));
        }
        if (patch.has("maxItemAmount")) {
            config.set("shop.max-item-amount", clampInt(patch.optInt("maxItemAmount", 2304), 1, 100000));
        }
        if (patch.has("couponEnabled")) {
            config.set("coupon.enabled", patch.optBoolean("couponEnabled", false));
        }
        if (patch.has("leaderboardEnabled")) {
            config.set("leaderboard.enabled", patch.optBoolean("leaderboardEnabled", false));
        }
        if (patch.has("allowRegistration")) {
            config.set("web.allow-registration", patch.optBoolean("allowRegistration", true));
        }
        if (patch.has("requireActivation")) {
            config.set("web.require-activation", patch.optBoolean("requireActivation", true));
        }
        if (patch.has("announcementEnabled")) {
            config.set("announcement.enabled", patch.optBoolean("announcementEnabled", false));
        }
        if (patch.has("announcementLevel")) {
            config.set("announcement.level", normalizeAnnouncementLevel(patch.optString("announcementLevel", "info")));
        }
        if (patch.has("announcementTitle")) {
            String title = safeString(patch.optString("announcementTitle", ""), "系统公告");
            if (title.length() > 80) {
                title = title.substring(0, 80);
            }
            config.set("announcement.title", title);
        }
        if (patch.has("announcementContent")) {
            String content = patch.optString("announcementContent", "");
            content = content == null ? "" : content.trim();
            if (content.length() > 2000) {
                content = content.substring(0, 2000);
            }
            config.set("announcement.content", content);
        }
        return fromConfig(config);
    }

    private static String normalizeAnnouncementLevel(String raw) {
        if (raw == null) {
            return "info";
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("warning".equals(v) || "warn".equals(v)) {
            return "warning";
        }
        if ("important".equals(v) || "danger".equals(v) || "error".equals(v)) {
            return "important";
        }
        return "info";
    }

    private static String sanitizeFloodgatePrefix(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.length() > 8) {
            trimmed = trimmed.substring(0, 8);
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                return "";
            }
        }
        return trimmed;
    }

    private static String safeString(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim();
    }

    private static String sanitizeRelativePath(String value, String fallback) {
        String s = safeString(value, fallback);
        if (s.contains("..") || s.startsWith("/") || s.startsWith("\\") || s.contains(":")) {
            return fallback;
        }
        return s;
    }

    private static String normalizeAdminPath(String raw) {
        String p = safeString(raw, "/admin");
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if ("/".equals(p) || p.startsWith("/api")) {
            return "/admin";
        }
        return p;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clampLong(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}

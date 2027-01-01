package com.gbc.server.storage;

import com.gbc.server.config.PluginSettings;

import java.io.File;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Map;
import java.util.logging.Logger;

/**
 * 存储后端工厂：负责按配置打开 JSON（默认）或可选外置 SQLite 仓储，
 * 处理 v0.2.0 老版 SQLite 库的自动兼容检测，并提供无损互迁能力。
 */
public final class StorageFactory {
    private StorageFactory() {
    }

    public static final class MigrationResult {
        public final String sourceBackend;
        public final String targetBackend;
        public final String targetLocation;
        public final int userCount;
        public final int shopItemCount;
        public final int couponCount;
        public final int pendingDeliveryCount;
        public final int adminCount;

        public MigrationResult(String sourceBackend, String targetBackend, String targetLocation,
                               int userCount, int shopItemCount, int couponCount,
                               int pendingDeliveryCount, int adminCount) {
            this.sourceBackend = sourceBackend;
            this.targetBackend = targetBackend;
            this.targetLocation = targetLocation;
            this.userCount = userCount;
            this.shopItemCount = shopItemCount;
            this.couponCount = couponCount;
            this.pendingDeliveryCount = pendingDeliveryCount;
            this.adminCount = adminCount;
        }
    }

    public static PluginSettings.DatabaseType resolveEffectiveType(File dataDir, PluginSettings settings) {
        if (settings.databaseTypeExplicit) {
            return settings.databaseType;
        }
        File legacyDb = new File(dataDir, settings.databaseFilename);
        File jsonDir = new File(dataDir, settings.databaseJsonDir);
        if (legacyDb.isFile() && legacyDb.length() > 0 && !JsonRepository.hasExistingData(jsonDir)) {
            return PluginSettings.DatabaseType.SQLITE;
        }
        return settings.databaseType;
    }

    /**
     * 为 config.yml 自动升级补齐生成兼容覆盖映射：
     * 若老版本升级检测到非空 gbcserver.db 且旧配置未显式设置 database.type，
     * 补齐配置时将 database.type 固定写入 "sqlite"，避免被默认 "json" 覆盖而丢失老库识别。
     */
    public static Map<String, Object> buildConfigSyncOverrides(File dataDir, PluginSettings settings) {
        if (!settings.databaseTypeExplicit
                && resolveEffectiveType(dataDir, settings) == PluginSettings.DatabaseType.SQLITE) {
            return Collections.<String, Object>singletonMap("database.type", "sqlite");
        }
        return Collections.emptyMap();
    }

    public static GbcRepository open(File dataDir, PluginSettings settings, Logger logger) throws SQLException {
        PluginSettings.DatabaseType effective = resolveEffectiveType(dataDir, settings);
        if (!settings.databaseTypeExplicit && effective == PluginSettings.DatabaseType.SQLITE && logger != null) {
            logger.info("检测到已有 SQLite 数据库 (" + settings.databaseFilename
                    + ") 且 config.yml 未显式设置 database.type，已自动沿用 SQLite 模式以保护旧数据。"
                    + "如需切换至内置 JSON 存储，可执行 /gbc admin db migrate json 后在 config.yml 设置 database.type: json。");
        }
        return openExplicit(effective, dataDir, settings, logger);
    }

    public static GbcRepository openExplicit(PluginSettings.DatabaseType type, File dataDir,
                                             PluginSettings settings, Logger logger) throws SQLException {
        if (type == PluginSettings.DatabaseType.SQLITE) {
            File driverDir = new File(dataDir, settings.sqliteDriverDir);
            SqliteDriverLoader.ResolvedDriver resolved = SqliteDriverLoader.load(
                    driverDir, settings.sqliteAutoDownload, settings.sqliteDriverUrl, logger);
            if (logger != null) {
                logger.info("SQLite 存储已启用，驱动来源: " + resolved.source);
            }
            File dbFile = new File(dataDir, settings.databaseFilename);
            DatabaseManager dm = new DatabaseManager(dbFile, resolved.driver);
            return new SqliteRepository(dm);
        }
        File jsonDir = new File(dataDir, settings.databaseJsonDir);
        return new JsonRepository(jsonDir, logger);
    }

    /**
     * 将当前运行中的仓储数据完整导出并导入到目标后端（json <-> sqlite）。
     * 迁移完成后不会热替换运行中的后端，需管理员修改 config.yml 中的 database.type 并重启服务端。
     */
    public static MigrationResult migrate(GbcRepository currentRepo, PluginSettings.DatabaseType targetType,
                                          File dataDir, PluginSettings settings, Logger logger) throws SQLException {
        if (currentRepo == null) {
            throw new SQLException("当前存储后端未初始化");
        }
        String targetName = targetType.configValue();
        if (targetName.equalsIgnoreCase(currentRepo.getBackendName())) {
            throw new IllegalArgumentException("当前已经在使用 " + targetName + " 存储后端，无需迁移。");
        }
        currentRepo.flush();
        StorageSnapshot snapshot = currentRepo.exportSnapshot();
        GbcRepository targetRepo = openExplicit(targetType, dataDir, settings, logger);
        try {
            targetRepo.importSnapshot(snapshot);
            targetRepo.flush();
            return new MigrationResult(
                    currentRepo.getBackendName(),
                    targetRepo.getBackendName(),
                    targetRepo.getStorageLocation(),
                    snapshot.users.size(),
                    snapshot.shopItems.size(),
                    snapshot.coupons.size(),
                    snapshot.pendingDeliveries.size(),
                    snapshot.adminUsers.size()
            );
        } finally {
            targetRepo.close();
        }
    }
}

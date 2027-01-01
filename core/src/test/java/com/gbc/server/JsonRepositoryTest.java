package com.gbc.server;

import com.gbc.server.config.ConfigStore;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.service.GbcService;
import com.gbc.server.storage.GbcRepository;
import com.gbc.server.storage.JsonRepository;
import com.gbc.server.storage.StorageFactory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 验证默认 JSON 存储后端的完整业务行为、重启持久化、.bak 损坏恢复、
 * v0.2.0 老版 SQLite 自动兼容检测以及 json <-> sqlite 无损双向迁移。
 */
public class JsonRepositoryTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final Logger TEST_LOGGER = Logger.getLogger("JsonRepositoryTest");

    private PluginSettings createEnabledSettings(boolean explicitType, String dbType) {
        ConfigStore.YamlFileConfigStore store = new ConfigStore.YamlFileConfigStore();
        if (explicitType) {
            store.set("database.type", dbType);
        }
        store.set("database.json-dir", "data");
        store.set("database.filename", "gbcserver.db");
        store.set("whitelist.mode", "web_auth");
        store.set("signin.enabled", true);
        store.set("signin.base-points", 15);
        store.set("shop.enabled", true);
        store.set("coupon.enabled", true);
        store.set("leaderboard.enabled", true);
        return PluginSettings.fromConfig(store);
    }

    @Test
    public void testFullLifecycleAndPersistenceAcrossRestart() throws Exception {
        File dataDir = tempFolder.newFolder("json_lifecycle");
        PluginSettings settings = createEnabledSettings(true, "json");

        String shopItemId;
        String couponCode;
        try (GbcRepository repo = StorageFactory.open(dataDir, settings, TEST_LOGGER)) {
            assertEquals("json", repo.getBackendName());
            GbcService service = new GbcService(repo, settings);

            // 1. 注册、网页授权与白名单校验
            Models.UserProfile alice = service.registerPlayer("Alice", "secret123", "active");
            assertNotNull(alice);
            assertFalse(service.checkPreLogin("Alice").allowed);
            assertNotNull(service.authenticateWebPlayer("Alice", "secret123"));
            assertTrue(service.checkPreLogin("Alice").allowed);
            assertNull(service.authenticateWebPlayer("Alice", "wrongpass"));

            // 2. 签到与防重签
            Models.SignInResult s1 = service.signIn("Alice");
            assertTrue(s1.success);
            assertEquals(15, s1.totalPoints);
            Models.SignInResult s2 = service.signIn("Alice");
            assertFalse(s2.success);

            // 3. 在线时长脏标记（关闭时自动刷盘）
            service.addOnlineTime("Alice", 120_000L);

            // 4. 商城上架与购买（生成待发货记录）
            Models.ShopItem item = service.addShopItem("钻石", "minecraft:diamond", 4, 10, 2, "测试商品");
            shopItemId = item.id;
            Models.PurchaseResult pr = service.purchaseShopItem("Alice", shopItemId);
            assertTrue(pr.success);
            assertEquals(5, pr.remainingPoints);

            // 5. 兑换码创建与核销
            Models.CouponRecord coupon = service.createCoupon(
                    "WELCOME2026",
                    Arrays.asList(
                            new Models.CouponReward("minecraft:emerald", 3),
                            new Models.CouponReward("minecraft:gold_ingot", 5)
                    ),
                    null,
                    30,
                    true
            );
            couponCode = coupon.code;
            Models.RedeemResult rr1 = service.redeemCoupon("Alice", couponCode);
            assertTrue(rr1.success);
            Models.RedeemResult rr2 = service.redeemCoupon("Alice", couponCode);
            assertFalse(rr2.success);

            // 6. 管理员账号设置与认证
            service.setAdminAccount("admin", "AdminPass123");
            assertTrue(service.hasAdminUser());
            assertTrue(service.verifyAdminLogin("admin", "AdminPass123"));
            assertFalse(service.verifyAdminLogin("admin", "badpass"));
        }

        // 重启后重新打开，验证所有数据完整落盘
        try (GbcRepository reopened = StorageFactory.open(dataDir, settings, TEST_LOGGER)) {
            GbcService service = new GbcService(reopened, settings);

            Models.UserProfile alice = service.getUserByName("Alice");
            assertNotNull(alice);
            assertEquals(5, alice.points);
            assertEquals(1, alice.totalDays);
            assertEquals(120_000L, alice.onlineTimeMs);
            assertNotNull(service.authenticateWebPlayer("Alice", "secret123"));

            // 重复签到仍被拦截
            assertFalse(service.signIn("Alice").success);

            // 商城库存已扣减至 1
            List<Models.ShopItem> items = service.listShopItems();
            assertEquals(1, items.size());
            assertEquals(shopItemId, items.get(0).id);
            assertEquals(Integer.valueOf(1), items.get(0).stock);

            // 待发货记录包含商城 1 条 + 兑换码礼包 1 条（内含 2 个物品）= 2 条
            List<Models.PendingDelivery> pending = service.getPendingDeliveries("Alice");
            assertEquals(2, pending.size());
            int totalRewardItems = pending.get(0).items.size() + pending.get(1).items.size();
            assertEquals(3, totalRewardItems);
            service.completePendingDelivery(pending.get(0).id);
            assertEquals(1, service.getPendingDeliveries("Alice").size());

            // 兑换码核销记录保留，防重复兑换
            assertFalse(service.redeemCoupon("Alice", couponCode).success);

            // 管理员账号保留
            assertTrue(service.verifyAdminLogin("admin", "AdminPass123"));
        }
    }

    @Test
    public void testBakRecoveryWhenPrimaryJsonCorrupted() throws Exception {
        File jsonDir = tempFolder.newFolder("json_recovery");
        PluginSettings settings = createEnabledSettings(true, "json");

        try (JsonRepository repo = new JsonRepository(jsonDir, TEST_LOGGER)) {
            GbcService service = new GbcService(repo, settings);
            service.registerPlayer("Bob", "bobpass123", "active");
            // 第二次写入触发生成 users.json.bak
            service.adjustPoints("Bob", 88, true);
            // 第三次写入确保 users.json.bak 中已有 Bob（含 88 积分）
            service.adjustPoints("Bob", 99, true);
        }

        File primary = new File(jsonDir, "users.json");
        File backup = new File(jsonDir, "users.json.bak");
        assertTrue(primary.isFile());
        assertTrue(backup.isFile());

        // 模拟断电导致主文件截断损坏
        Files.write(primary.toPath(), "{corrupted-json".getBytes(StandardCharsets.UTF_8));

        try (JsonRepository recovered = new JsonRepository(jsonDir, TEST_LOGGER)) {
            GbcService service = new GbcService(recovered, settings);
            Models.UserProfile bob = service.getUserByName("Bob");
            assertNotNull(bob);
            assertEquals("Bob", bob.name);
            assertEquals(88, bob.points);
            assertNotNull(service.authenticateWebPlayer("Bob", "bobpass123"));
        }
    }

    @Test
    public void testLegacySqliteAutoDetection() throws Exception {
        File dataDir = tempFolder.newFolder("legacy_detect");

        // 1. 全新空目录、未显式设置 database.type -> 默认 JSON
        PluginSettings implicitSettings = createEnabledSettings(false, "json");
        assertEquals(PluginSettings.DatabaseType.JSON,
                StorageFactory.resolveEffectiveType(dataDir, implicitSettings));

        // 2. 存在非空 gbcserver.db 且无 JSON 数据、未显式设置 database.type -> 自动沿用 SQLITE
        File legacyDb = new File(dataDir, "gbcserver.db");
        Files.write(legacyDb.toPath(), "SQLite format 3\0placeholder".getBytes(StandardCharsets.UTF_8));
        assertEquals(PluginSettings.DatabaseType.SQLITE,
                StorageFactory.resolveEffectiveType(dataDir, implicitSettings));

        // 3. 显式设置 database.type: json -> 尊重显式配置，不回退 SQLITE
        PluginSettings explicitJson = createEnabledSettings(true, "json");
        assertEquals(PluginSettings.DatabaseType.JSON,
                StorageFactory.resolveEffectiveType(dataDir, explicitJson));
    }

    @Test
    public void testBidirectionalLosslessMigrationJsonAndSqlite() throws Exception {
        File dataDir = tempFolder.newFolder("migration_roundtrip");
        PluginSettings jsonSettings = createEnabledSettings(true, "json");
        PluginSettings sqliteSettings = createEnabledSettings(true, "sqlite");

        // 步骤 1：在 JSON 后端写入全量 5 域数据
        try (GbcRepository jsonRepo = StorageFactory.openExplicit(
                PluginSettings.DatabaseType.JSON, dataDir, jsonSettings, TEST_LOGGER)) {
            GbcService service = new GbcService(jsonRepo, jsonSettings);
            service.registerPlayer("Charlie", "charlie999", "active");
            service.signIn("Charlie");
            service.addOnlineTime("Charlie", 300_000L);
            Models.ShopItem item = service.addShopItem("金苹果", "minecraft:golden_apple", 2, 5, 10, "补血");
            service.purchaseShopItem("Charlie", item.id);
            Models.CouponRecord coupon = service.createCoupon(
                    "MIGRATE01",
                    Collections.singletonList(new Models.CouponReward("minecraft:iron_ingot", 16)),
                    "Charlie",
                    15,
                    true
            );
            assertTrue(service.redeemCoupon("Charlie", coupon.code).success);
            service.setAdminAccount("rootadmin", "RootPass1234");

            // 迁移至同类型应拒绝
            try {
                StorageFactory.migrate(jsonRepo, PluginSettings.DatabaseType.JSON, dataDir, jsonSettings, TEST_LOGGER);
                fail("Expected IllegalArgumentException when migrating to same backend");
            } catch (IllegalArgumentException expected) {
                // expected
            }

            // 步骤 2：JSON -> SQLite
            StorageFactory.MigrationResult toSqlite = StorageFactory.migrate(
                    jsonRepo, PluginSettings.DatabaseType.SQLITE, dataDir, sqliteSettings, TEST_LOGGER);
            assertEquals("json", toSqlite.sourceBackend);
            assertEquals("sqlite", toSqlite.targetBackend);
            assertEquals(1, toSqlite.userCount);
            assertEquals(1, toSqlite.shopItemCount);
            assertEquals(1, toSqlite.couponCount);
            assertEquals(2, toSqlite.pendingDeliveryCount);
            assertEquals(1, toSqlite.adminCount);
        }

        // 步骤 3：打开 SQLite 校验全部字段，并反向迁移 SQLite -> JSON（写到新目录）
        File roundTripDir = tempFolder.newFolder("migration_back_to_json");
        try (GbcRepository sqliteRepo = StorageFactory.openExplicit(
                PluginSettings.DatabaseType.SQLITE, dataDir, sqliteSettings, TEST_LOGGER)) {
            assertEquals("sqlite", sqliteRepo.getBackendName());
            GbcService service = new GbcService(sqliteRepo, sqliteSettings);

            Models.UserProfile charlie = service.getUserByName("Charlie");
            assertNotNull(charlie);
            assertEquals(10, charlie.points);
            assertEquals(1, charlie.totalDays);
            assertEquals(300_000L, charlie.onlineTimeMs);
            assertNotNull(service.authenticateWebPlayer("Charlie", "charlie999"));
            assertFalse(service.signIn("Charlie").success);
            assertFalse(service.redeemCoupon("Charlie", "MIGRATE01").success);
            assertEquals(2, service.getPendingDeliveries("Charlie").size());
            assertTrue(service.verifyAdminLogin("rootadmin", "RootPass1234"));

            StorageFactory.MigrationResult backToJson = StorageFactory.migrate(
                    sqliteRepo, PluginSettings.DatabaseType.JSON, roundTripDir, jsonSettings, TEST_LOGGER);
            assertEquals("sqlite", backToJson.sourceBackend);
            assertEquals("json", backToJson.targetBackend);
            assertEquals(1, backToJson.userCount);
            assertEquals(1, backToJson.shopItemCount);
            assertEquals(1, backToJson.couponCount);
            assertEquals(2, backToJson.pendingDeliveryCount);
            assertEquals(1, backToJson.adminCount);
        }

        // 步骤 4：打开回迁后的 JSON 仓储再次校验一致性
        try (GbcRepository finalJson = StorageFactory.openExplicit(
                PluginSettings.DatabaseType.JSON, roundTripDir, jsonSettings, TEST_LOGGER)) {
            GbcService service = new GbcService(finalJson, jsonSettings);
            Models.UserProfile charlie = service.getUserByName("Charlie");
            assertNotNull(charlie);
            assertEquals(10, charlie.points);
            assertEquals(300_000L, charlie.onlineTimeMs);
            assertNotNull(service.authenticateWebPlayer("Charlie", "charlie999"));
            assertFalse(service.signIn("Charlie").success);
            assertFalse(service.redeemCoupon("Charlie", "MIGRATE01").success);
            assertEquals(2, service.getPendingDeliveries("Charlie").size());
            assertTrue(service.verifyAdminLogin("rootadmin", "RootPass1234"));
        }
    }

    @Test
    public void testFilteredUsersOverviewShopUpdateAndRefreshAuth() throws Exception {
        File dataDir = tempFolder.newFolder("v040_features");
        PluginSettings settings = createEnabledSettings(true, "json");

        try (GbcRepository repo = StorageFactory.open(dataDir, settings, TEST_LOGGER)) {
            GbcService service = new GbcService(repo, settings);
            service.registerPlayer("Alice_One", "pass123456", "active");
            service.registerPlayer("Bob_Pending", "pass123456", "inactive");
            service.registerPlayer("Carol_Ban", "pass123456", "active");
            service.updateUserStatus("Carol_Ban", "banned");

            assertEquals(3, service.countUsersFiltered("", ""));
            assertEquals(1, service.countUsersFiltered("alice", "active"));
            assertEquals(1, service.countUsersFiltered("", "inactive"));
            assertEquals(1, service.countUsersFiltered("", "banned"));
            assertEquals("Alice_One", service.listUsersFiltered("alice", "active", 20, 0).get(0).name);

            Models.OverviewStats stats = service.getOverviewStats();
            assertEquals(3, stats.totalUsers);
            assertEquals(1, stats.activeUsers);
            assertEquals(1, stats.inactiveUsers);
            assertEquals(1, stats.bannedUsers);

            assertFalse(service.checkPreLogin("Alice_One").allowed);
            assertNotNull(service.refreshPlayerWebAuth("Alice_One"));
            assertTrue(service.checkPreLogin("Alice_One").allowed);

            Models.ShopItem created = service.addShopItem("铁锭", "minecraft:iron_ingot", 8, 20, 10, "旧说明");
            Models.ShopItem updated = service.updateShopItem(created.id, "精炼铁锭", "minecraft:iron_block", 2, 50, null, "新说明");
            assertNotNull(updated);
            assertEquals("精炼铁锭", updated.name);
            assertEquals("minecraft:iron_block", updated.itemId);
            assertEquals(2, updated.amount);
            assertEquals(50, updated.points);
            assertNull(updated.stock);
            assertEquals("新说明", updated.description);
        }
    }
}

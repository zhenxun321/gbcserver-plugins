package com.gbc.server;

import com.gbc.server.config.BukkitConfigAdapter;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import com.gbc.server.service.PasswordUtil;
import com.gbc.server.storage.DatabaseManager;
import com.gbc.server.web.EmbeddedWebServer;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.Assert.*;

public class GbcServiceTest {
    private DatabaseManager db;
    private GbcService service;

    @Before
    public void setUp() throws Exception {
        db = new DatabaseManager("jdbc:sqlite::memory:");
        service = new GbcService(db, PluginSettings.defaultsForTest());
    }

    @After
    public void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    public void testPortableEditionDefaultsOnlyWhitelistEnabled() {
        PluginSettings defaults = PluginSettings.fromConfig(BukkitConfigAdapter.wrap(new YamlConfiguration()));
        assertEquals(PluginSettings.WhitelistMode.WEB_AUTH, defaults.whitelistMode);
        assertTrue(defaults.webEnabled);
        assertFalse(defaults.signInEnabled);
        assertFalse(defaults.shopEnabled);
        assertFalse(defaults.couponEnabled);
        assertFalse(defaults.leaderboardEnabled);
        assertFalse(defaults.autoCreateUserOnJoin);
    }

    @Test
    public void testSignInShopAndDeliveryLedger() throws Exception {
        Models.UserProfile user = service.registerPlayer("Steve_01", "secret123", "active");
        assertEquals("Steve_01", user.name);
        assertEquals(0, user.points);

        Models.SignInResult first = service.signIn("Steve_01");
        assertTrue(first.success);
        assertEquals(10, first.pointsEarned);
        assertEquals(10, first.totalPoints);
        assertEquals(1, first.consecutiveDays);

        Models.SignInResult second = service.signIn("Steve_01");
        assertFalse(second.success);

        Models.ShopItem item = service.addShopItem("钻石", "minecraft:diamond", 2, 8, 1, "测试商品");
        Models.PurchaseResult buy1 = service.purchaseShopItem("Steve_01", item.id);
        assertTrue(buy1.success);
        assertEquals(2, buy1.remainingPoints);

        List<Models.PendingDelivery> pending = service.getPendingDeliveries("Steve_01");
        assertEquals(1, pending.size());
        assertEquals("minecraft:diamond", pending.get(0).items.get(0).itemId);
        assertEquals(2, pending.get(0).items.get(0).amount);
        assertTrue(service.completePendingDelivery(pending.get(0).id));
        assertTrue(service.getPendingDeliveries("Steve_01").isEmpty());

        // 库存已为 0，再次购买应失败
        Models.PurchaseResult buy2 = service.purchaseShopItem("Steve_01", item.id);
        assertFalse(buy2.success);
    }

    @Test
    public void testWhitelistModesAndWebAuth() throws Exception {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("whitelist.mode", "web_auth");
        cfg.set("whitelist.web-auth-window-minutes", 15);
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(cfg)));

        service.registerPlayer("Alex_99", "pass1234", "active");

        // 未网页登录前，web_auth 模式拒绝进服
        Models.WhitelistCheckResult beforeLogin = service.checkPreLogin("Alex_99");
        assertFalse(beforeLogin.allowed);

        // 网页登录后授予授权窗口，允许进服
        Models.UserProfile authed = service.authenticateWebPlayer("Alex_99", "pass1234");
        assertNotNull(authed);
        assertTrue(authed.authorizedUntil > System.currentTimeMillis());
        assertTrue(service.checkPreLogin("Alex_99").allowed);

        // 封禁后立即拒绝
        assertTrue(service.updateUserStatus("Alex_99", "banned"));
        assertFalse(service.checkPreLogin("Alex_99").allowed);
    }

    @Test
    public void testCouponRedemptionAndPlaytimeLeaderboard() throws Exception {
        service.registerPlayer("PlayerA", "abcdef12", "active");
        service.registerPlayer("PlayerB", "abcdef12", "active");

        Models.CouponRecord coupon = service.createCoupon(
                "WELCOME2026",
                Collections.singletonList(new Models.CouponReward("minecraft:emerald", 5)),
                "PlayerA",
                7,
                true
        );
        assertEquals("WELCOME2026", coupon.code);

        // 非指定玩家无法领取
        assertFalse(service.redeemCoupon("PlayerB", "WELCOME2026").success);
        // 指定玩家可领取一次
        Models.RedeemResult ok = service.redeemCoupon("PlayerA", "welcome2026");
        assertTrue(ok.success);
        // 不可重复领取
        assertFalse(service.redeemCoupon("PlayerA", "WELCOME2026").success);

        service.addOnlineTime("PlayerA", 600_000L);
        service.addOnlineTime("PlayerB", 1_800_000L);
        List<Models.LeaderboardEntry> byTime = service.getLeaderboard("time", 10);
        assertEquals(2, byTime.size());
        assertEquals("PlayerB", byTime.get(0).name);
        assertEquals("PlayerA", byTime.get(1).name);
    }

    @Test
    public void testEmbeddedWebServerAndRuntimeConfigToggle() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("web.enabled", true);
        cfg.set("web.bind-host", "127.0.0.1");
        cfg.set("web.port", port);
        // 初始遵循便携版默认：仅启用白名单，签到/商城/兑换码/排行均为关闭
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(cfg)));
        service.setAdminAccount("admin", "AdminPass123");

        final AtomicReference<String> deliveredPlayer = new AtomicReference<>();
        EmbeddedWebServer.ServerBridge bridge = new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("TestMC", "1.20.4", "Hello GBC", 1, 20,
                        Arrays.asList("Steve"), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration);
            }

            @Override
            public List<String> listServerMaterials() {
                return Arrays.asList("minecraft:diamond", "minecraft:emerald");
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return "minecraft:diamond".equals(itemId);
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
                deliveredPlayer.set(playerName);
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                PluginSettings next = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(cfg), patch);
                service.updateSettings(next);
                return next;
            }
        };

        EmbeddedWebServer web = new EmbeddedWebServer(service, bridge, Logger.getLogger("test"));
        web.start();
        try {
            String base = "http://127.0.0.1:" + port;
            // 默认状态下扩展功能均为关闭，排行榜接口返回 403
            JSONObject initialStatus = httpJson("GET", base + "/api/status", null, null);
            assertTrue(initialStatus.getBoolean("success"));
            assertFalse(initialStatus.getBoolean("signInEnabled"));
            assertFalse(initialStatus.getBoolean("shopEnabled"));
            assertFalse(initialStatus.getBoolean("leaderboardEnabled"));
            assertEquals(403, httpRaw("GET", base + "/api/leaderboard", null, null).status);

            // 管理员登录后通过 Web 在线开启签到、商城与排行榜
            HttpResp adminLogin = httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}", null);
            assertEquals(200, adminLogin.status);
            assertNotNull(adminLogin.cookie);

            JSONObject cfgUpdate = httpJson("POST", base + "/api/admin/config",
                    "{\"signInEnabled\":true,\"shopEnabled\":true,\"leaderboardEnabled\":true}",
                    adminLogin.cookie);
            assertTrue(cfgUpdate.getBoolean("success"));
            assertTrue(cfgUpdate.getJSONObject("config").getBoolean("signInEnabled"));
            assertTrue(cfgUpdate.getJSONObject("config").getBoolean("shopEnabled"));

            // 玩家自助注册默认待激活，未激活前无法登录；管理员激活后可正常登录、签到与购买
            JSONObject reg = httpJson("POST", base + "/api/auth/register",
                    "{\"username\":\"WebUser1\",\"password\":\"pass1234\"}", null);
            assertTrue(reg.getBoolean("success"));
            assertTrue(reg.getBoolean("requireActivation"));
            assertEquals("inactive", reg.getJSONObject("user").getString("status"));

            HttpResp blockedLogin = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"WebUser1\",\"password\":\"pass1234\"}", null);
            assertEquals(403, blockedLogin.status);

            JSONObject activateResp = httpJson("POST", base + "/api/admin/users/action",
                    "{\"action\":\"activate\",\"username\":\"WebUser1\"}", adminLogin.cookie);
            assertTrue(activateResp.getBoolean("success"));

            HttpResp loginResp = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"WebUser1\",\"password\":\"pass1234\"}", null);
            assertEquals(200, loginResp.status);
            assertNotNull(loginResp.cookie);

            // 关闭 requireActivation 后，新注册账号直接激活并可立即登录
            JSONObject toggleActivation = httpJson("POST", base + "/api/admin/config",
                    "{\"requireActivation\":false}", adminLogin.cookie);
            assertTrue(toggleActivation.getBoolean("success"));
            assertFalse(toggleActivation.getJSONObject("config").getBoolean("requireActivation"));

            JSONObject reg2 = httpJson("POST", base + "/api/auth/register",
                    "{\"username\":\"WebUser2\",\"password\":\"pass1234\"}", null);
            assertTrue(reg2.getBoolean("success"));
            assertFalse(reg2.getBoolean("requireActivation"));
            assertEquals("active", reg2.getJSONObject("user").getString("status"));

            HttpResp loginResp2 = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"WebUser2\",\"password\":\"pass1234\"}", null);
            assertEquals(200, loginResp2.status);

            JSONObject sign = httpJson("POST", base + "/api/player/sign", "{}", loginResp.cookie);
            assertTrue(sign.getBoolean("success"));
            assertEquals(10, sign.getInt("totalPoints"));

            service.addShopItem("测试钻石", "minecraft:diamond", 1, 5, 10, "");
            String shopId = service.listShopItems().get(0).id;
            JSONObject buy = httpJson("POST", base + "/api/shop/purchase",
                    "{\"itemId\":\"" + shopId + "\"}", loginResp.cookie);
            assertTrue(buy.getBoolean("success"));
            assertEquals("WebUser1", deliveredPlayer.get());

            // 排行榜开启后正常返回 200
            assertEquals(200, httpRaw("GET", base + "/api/leaderboard", null, null).status);
        } finally {
            web.stop();
        }
    }

    @Test
    public void testRegisterCannotTakeoverPasswordlessAccount() throws Exception {
        // 管理员预先添加无密码白名单账号
        assertTrue(service.updateUserStatus("Victim_01", "active"));
        try {
            service.registerPlayer("Victim_01", "hijack123", "active");
            fail("公开注册不应允许覆盖无密码白名单账号");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("已存在"));
        }
    }

    @Test
    public void testBannedUserCannotRedeemCouponAndMalformedExpiryFailsClosed() throws Exception {
        service.registerPlayer("BanPlayer", "pass1234", "active");
        service.createCoupon("BANCHECK",
                Collections.singletonList(new Models.CouponReward("minecraft:diamond", 1)),
                null, 7, false);
        assertTrue(service.updateUserStatus("BanPlayer", "banned"));
        Models.RedeemResult denied = service.redeemCoupon("BanPlayer", "BANCHECK");
        assertFalse(denied.success);
        assertTrue(denied.message.contains("封禁"));

        // 损坏 expires_at 应 fail-closed 拒绝兑换
        service.registerPlayer("GoodPlayer", "pass1234", "active");
        db.inTransaction(new DatabaseManager.SqlCallback<Void>() {
            @Override
            public Void execute(Connection conn) throws SQLException {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE coupons SET expires_at = 'not-a-timestamp' WHERE code = 'BANCHECK'")) {
                    ps.executeUpdate();
                }
                return null;
            }
        });
        Models.RedeemResult broken = service.redeemCoupon("GoodPlayer", "BANCHECK");
        assertFalse(broken.success);
    }

    @Test
    public void testPointsOverflowAndClosedDatabaseGuard() throws Exception {
        service.registerPlayer("RichPlayer", "pass1234", "active");
        Models.UserProfile maxPts = service.adjustPoints("RichPlayer", Integer.MAX_VALUE, true);
        assertEquals(Integer.MAX_VALUE, maxPts.points);
        Models.UserProfile afterAdd = service.adjustPoints("RichPlayer", 100, false);
        assertEquals(Integer.MAX_VALUE, afterAdd.points);

        db.close();
        try {
            service.getUserByName("RichPlayer");
            fail("关闭后的数据库不应静默重连");
        } catch (SQLException expected) {
            assertTrue(expected.getMessage().contains("已关闭"));
        }
        db = null;
    }

    @Test
    public void testWebSecuritySetupProxyCsrfSessionInvalidationAndAdminPath() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("web.enabled", true);
        cfg.set("web.bind-host", "127.0.0.1");
        cfg.set("web.port", port);
        cfg.set("web.admin-path", "/secret-panel");
        cfg.set("web.trust-proxy-headers", false);
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(cfg)));

        EmbeddedWebServer.ServerBridge bridge = new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("SecMC", "1.20.4", "Sec", 0, 20,
                        Collections.<String>emptyList(), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration, "/admin".equals(s.webAdminPath));
            }

            @Override
            public List<String> listServerMaterials() {
                return Collections.singletonList("minecraft:diamond");
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return "minecraft:diamond".equals(itemId);
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                PluginSettings next = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(cfg), patch);
                service.updateSettings(next);
                return next;
            }
        };

        EmbeddedWebServer web = new EmbeddedWebServer(service, bridge, Logger.getLogger("test-sec"));
        web.start();
        try {
            String base = "http://127.0.0.1:" + port;
            // 1. 自定义 admin-path 隐藏 /admin.html 并返回 defaultAdminPath=false
            assertEquals(404, httpRaw("GET", base + "/admin.html", null, null).status);
            HttpResp customAdmin = httpRaw("GET", base + "/secret-panel", null, null);
            assertEquals(200, customAdmin.status);
            assertNotNull(customAdmin.csp);

            JSONObject status = httpJson("GET", base + "/api/status", null, null);
            assertFalse(status.getBoolean("defaultAdminPath"));

            // 2. 携带代理头时禁止 /api/admin/setup 防止公网抢注
            Map<String, String> proxyHdr = new HashMap<>();
            proxyHdr.put("X-Forwarded-For", "203.0.113.9");
            HttpResp setupProxy = httpRaw("POST", base + "/api/admin/setup",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}", null, proxyHdr);
            assertEquals(403, setupProxy.status);

            // 3. 跨站 Origin / Sec-Fetch-Site 拒绝 POST（使用原始 Socket 绕过 HttpURLConnection 对受限头的过滤）
            assertEquals(403, rawSocketPostStatus(port, "/api/admin/setup",
                    "Origin: https://evil.example.com\r\n",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}"));

            assertEquals(403, rawSocketPostStatus(port, "/api/admin/setup",
                    "Sec-Fetch-Site: cross-site\r\n",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}"));

            // 4. 正常本机初始化管理员并登录，验证 UTC+0 时区可保存为 0
            assertEquals(200, httpRaw("POST", base + "/api/admin/setup",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}", null).status);
            HttpResp adminLogin = httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"admin\",\"password\":\"AdminPass123\"}", null);
            assertEquals(200, adminLogin.status);

            JSONObject tzUpdate = httpJson("POST", base + "/api/admin/config",
                    "{\"signTimezoneOffsetHours\":0}", adminLogin.cookie);
            assertTrue(tzUpdate.getBoolean("success"));
            assertEquals(0, tzUpdate.getJSONObject("config").getInt("signTimezoneOffsetHours"));

            // 5. 管理员封禁玩家后，玩家旧 Session 立即失效
            service.registerPlayer("SessUser", "pass1234", "active");
            HttpResp playerLogin = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"SessUser\",\"password\":\"pass1234\"}", null);
            assertEquals(200, playerLogin.status);
            assertEquals(200, httpRaw("GET", base + "/api/player/me", null, playerLogin.cookie).status);

            HttpResp banResp = httpRaw("POST", base + "/api/admin/users/action",
                    "{\"action\":\"ban\",\"username\":\"SessUser\"}", adminLogin.cookie);
            assertEquals(200, banResp.status);
            assertEquals(401, httpRaw("GET", base + "/api/player/me", null, playerLogin.cookie).status);

            // 6. 操作不存在的玩家返回 404
            HttpResp banMissing = httpRaw("POST", base + "/api/admin/users/action",
                    "{\"action\":\"ban\",\"username\":\"NoSuchUser99\"}", adminLogin.cookie);
            assertEquals(404, banMissing.status);
        } finally {
            web.stop();
        }
    }

    @Test
    public void testResolveMaterialRejectsNonItemBlocks() {
        assertEquals(Material.DIAMOND, ItemDeliveryService.resolveMaterial("minecraft:diamond"));
        assertEquals(Material.DIAMOND, ItemDeliveryService.resolveMaterial("DIAMOND"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:air"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:cave_air"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:void_air"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:water"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:lava"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:fire"));
        assertNull(ItemDeliveryService.resolveMaterial("minecraft:wall_torch"));
        assertNull(ItemDeliveryService.resolveMaterial("LEGACY_DIAMOND"));
        assertNull(ItemDeliveryService.resolveMaterial("not_a_real_item"));
    }

    @Test
    public void testAuthAndPasswordChangeOutsideDbLock() throws Exception {
        service.registerPlayer("LockTestUser", "initPass123", "active");
        assertNull(service.authenticateWebPlayer("LockTestUser", "wrongPass"));
        assertNull(service.authenticateWebPlayer("NonExistentUser", "initPass123"));

        Models.UserProfile loggedIn = service.authenticateWebPlayer("LockTestUser", "initPass123");
        assertNotNull(loggedIn);
        assertTrue(loggedIn.authorizedUntil > System.currentTimeMillis());

        assertFalse(service.changePlayerPassword("LockTestUser", "wrongOld", "newPass456"));
        assertTrue(service.changePlayerPassword("LockTestUser", "initPass123", "newPass456"));
        assertNull(service.authenticateWebPlayer("LockTestUser", "initPass123"));
        assertNotNull(service.authenticateWebPlayer("LockTestUser", "newPass456"));

        assertTrue(service.updateUserStatus("LockTestUser", "banned"));
        try {
            service.authenticateWebPlayer("LockTestUser", "newPass456");
            fail("被封禁账号登录应抛出 IllegalStateException");
        } catch (IllegalStateException ex) {
            assertTrue(ex.getMessage().contains("封禁"));
        }

        service.setAdminAccount("adminCheck", "StrongAdmin99");
        assertTrue(service.verifyAdminLogin("adminCheck", "StrongAdmin99"));
        assertFalse(service.verifyAdminLogin("adminCheck", "WrongAdmin99"));
        assertFalse(service.verifyAdminLogin("unknownAdmin", "StrongAdmin99"));
    }

    @Test
    public void testWebServerTimeoutDefaultsAndBoundedPool() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("web.enabled", true);
        yaml.set("web.bind-host", "127.0.0.1");
        yaml.set("web.port", port);
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(yaml)));

        EmbeddedWebServer web = new EmbeddedWebServer(service, new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("TestMC", "1.21", "Test", 1, 20,
                        Collections.singletonList("Steve"), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration, "/admin".equals(s.webAdminPath));
            }

            @Override
            public List<String> listServerMaterials() {
                return Collections.singletonList("minecraft:diamond");
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return ItemDeliveryService.resolveMaterial(itemId) != null;
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                return service.getSettings();
            }
        }, Logger.getLogger("gbc-test-timeout"));

        web.start();
        try {
            assertNotNull(System.getProperty("sun.net.httpserver.maxReqTime"));
            assertNotNull(System.getProperty("sun.net.httpserver.maxRspTime"));
            String url = "http://127.0.0.1:" + port + "/api/status";
            for (int i = 0; i < 6; i++) {
                HttpResp resp = httpRaw("GET", url, null, null);
                assertEquals(200, resp.status);
            }
        } finally {
            web.stop();
        }
    }

    @Test
    public void testUtf8Password72ByteGuardAndWebAuthRevocation() throws Exception {
        // 25 个中文字符 = 75 字节（字符数 <= 72 但 UTF-8 字节 > 72），必须拦截避免 bcrypt 静默截断
        String tooLongUtf8 = "密密密密密密密密密密密密密密密密密密密密密密密密密";
        assertEquals(25, tooLongUtf8.length());
        assertTrue(tooLongUtf8.getBytes(StandardCharsets.UTF_8).length > 72);
        try {
            service.registerPlayer("Utf8User", tooLongUtf8, "active");
            fail("超过 72 UTF-8 字节的密码应被拒绝");
        } catch (IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("72"));
        }
        try {
            service.setAdminAccount("adminUtf8", tooLongUtf8);
            fail("超过 72 UTF-8 字节的管理员密码应被拒绝");
        } catch (IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("72"));
        }

        // 24 个中文字符 = 72 字节，允许注册
        String exact72Utf8 = "密密密密密密密密密密密密密密密密密密密密密密密密";
        assertEquals(72, exact72Utf8.getBytes(StandardCharsets.UTF_8).length);
        service.registerPlayer("Utf8User", exact72Utf8, "active");

        Models.UserProfile auth1 = service.authenticateWebPlayer("Utf8User", exact72Utf8);
        assertNotNull(auth1);
        assertTrue(auth1.authorizedUntil > System.currentTimeMillis());

        // 改密后应立即撤销 web_auth 进服授权窗口
        assertTrue(service.changePlayerPassword("Utf8User", exact72Utf8, "newPass789"));
        assertEquals(0L, service.getUserByName("Utf8User").authorizedUntil);

        // 重新登录后调用 setPlayerPassword（管理员重置密码）同样撤销 web_auth
        assertNotNull(service.authenticateWebPlayer("Utf8User", "newPass789"));
        assertTrue(service.getUserByName("Utf8User").authorizedUntil > 0L);
        service.setPlayerPassword("Utf8User", "resetPass999");
        assertEquals(0L, service.getUserByName("Utf8User").authorizedUntil);

        // 重新登录后 clearPlayerWebAuth 撤销 web_auth
        assertNotNull(service.authenticateWebPlayer("Utf8User", "resetPass999"));
        service.clearPlayerWebAuth("Utf8User");
        assertEquals(0L, service.getUserByName("Utf8User").authorizedUntil);
    }

    @Test
    public void testWebSecurityP2ShopDisabledLogoutSessionCapAndPagination() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("web.enabled", true);
        yaml.set("web.bind-host", "127.0.0.1");
        yaml.set("web.port", port);
        yaml.set("shop.enabled", false);
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(yaml)));

        service.setAdminAccount("adminP2", "AdminPass123");
        service.registerPlayer("PlayerA", "pass1234", "active");
        service.registerPlayer("PlayerB", "pass1234", "active");
        service.createCoupon("CP1", Collections.singletonList(new Models.CouponReward("minecraft:diamond", 1)), "", 10, true);
        service.createCoupon("CP2", Collections.singletonList(new Models.CouponReward("minecraft:emerald", 2)), "", 10, false);

        EmbeddedWebServer web = new EmbeddedWebServer(service, new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("TestMC", "1.21", "Test", 1, 20,
                        Collections.singletonList("PlayerA"), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration, "/admin".equals(s.webAdminPath));
            }

            @Override
            public List<String> listServerMaterials() {
                return Collections.singletonList("minecraft:diamond");
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return ItemDeliveryService.resolveMaterial(itemId) != null;
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                return service.getSettings();
            }
        }, Logger.getLogger("gbc-test-p2"));

        web.start();
        try {
            String base = "http://127.0.0.1:" + port;
            // 1. 商城关闭时公共接口返回 403，管理员接口 /api/admin/shop 仍返回 200
            assertEquals(403, httpRaw("GET", base + "/api/shop/items", null, null).status);
            HttpResp adminLogin = httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"adminP2\",\"password\":\"AdminPass123\"}", null);
            assertEquals(200, adminLogin.status);
            assertEquals(200, httpRaw("GET", base + "/api/admin/shop", null, adminLogin.cookie).status);

            // 2. 分页接口返回 total / limit / offset 且切片准确
            JSONObject usersPage = httpJson("GET", base + "/api/admin/users?limit=1&offset=1", null, adminLogin.cookie);
            assertEquals(2, usersPage.getInt("total"));
            assertEquals(1, usersPage.getJSONArray("users").length());
            JSONObject couponsPage = httpJson("GET", base + "/api/admin/coupons?limit=1&offset=0", null, adminLogin.cookie);
            assertEquals(2, couponsPage.getInt("total"));
            assertEquals(1, couponsPage.getJSONArray("coupons").length());

            // 3. 单账号会话上限（最多 5 个）：第 6 次登录淘汰最旧会话，但不影响 PlayerB
            HttpResp bLogin = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"PlayerB\",\"password\":\"pass1234\"}", null);
            assertEquals(200, bLogin.status);
            String firstACookie = null;
            String lastACookie = null;
            for (int i = 0; i < 6; i++) {
                HttpResp aLogin = httpRaw("POST", base + "/api/auth/login",
                        "{\"username\":\"PlayerA\",\"password\":\"pass1234\"}", null);
                assertEquals(200, aLogin.status);
                if (i == 0) {
                    firstACookie = aLogin.cookie;
                }
                lastACookie = aLogin.cookie;
            }
            assertEquals(401, httpRaw("GET", base + "/api/player/me", null, firstACookie).status);
            assertEquals(200, httpRaw("GET", base + "/api/player/me", null, lastACookie).status);
            assertEquals(200, httpRaw("GET", base + "/api/player/me", null, bLogin.cookie).status);

            // 4. 退出登录同步清除 web_auth 授权窗口
            assertTrue(service.getUserByName("PlayerA").authorizedUntil > 0L);
            assertEquals(200, httpRaw("POST", base + "/api/auth/logout", "{}", lastACookie).status);
            assertEquals(0L, service.getUserByName("PlayerA").authorizedUntil);
        } finally {
            web.stop();
        }
    }

    @Test
    public void testAdminWebPasswordChangeAndReadOnlyProfileLookup() throws Exception {
        // 只读查询不存在的玩家不应隐式建档
        assertNull(service.getUserByName("GhostPlayer"));
        assertEquals(0, service.countUsers());

        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("web.enabled", true);
        yaml.set("web.bind-host", "127.0.0.1");
        yaml.set("web.port", port);
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(yaml)));
        service.setAdminAccount("adminPwd", "OldAdminPass1");

        // service 层校验：过短密码抛出异常，旧密码错误返回 false
        try {
            service.changeAdminPassword("adminPwd", "OldAdminPass1", "short7");
            fail("少于 8 位的管理员新密码应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("8-72"));
        }
        assertFalse(service.changeAdminPassword("adminPwd", "WrongOldPass", "NewAdminPass2"));

        EmbeddedWebServer web = new EmbeddedWebServer(service, new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("TestMC", "1.21", "Test", 0, 20,
                        Collections.<String>emptyList(), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration, "/admin".equals(s.webAdminPath));
            }

            @Override
            public List<String> listServerMaterials() {
                return Collections.singletonList("minecraft:diamond");
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return ItemDeliveryService.resolveMaterial(itemId) != null;
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                return service.getSettings();
            }
        }, Logger.getLogger("gbc-test-admin-pwd"));

        web.start();
        try {
            String base = "http://127.0.0.1:" + port;
            // 未登录访问返回 401
            assertEquals(401, httpRaw("POST", base + "/api/admin/password",
                    "{\"oldPassword\":\"OldAdminPass1\",\"newPassword\":\"NewAdminPass2\"}", null).status);

            // 登录两个管理员会话，修改密码后旧会话均失效，新签发会话可用
            HttpResp sess1 = httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"adminPwd\",\"password\":\"OldAdminPass1\"}", null);
            HttpResp sess2 = httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"adminPwd\",\"password\":\"OldAdminPass1\"}", null);
            assertEquals(200, sess1.status);
            assertEquals(200, sess2.status);

            // 原密码错误返回 400
            assertEquals(400, httpRaw("POST", base + "/api/admin/password",
                    "{\"oldPassword\":\"BadOldPass\",\"newPassword\":\"NewAdminPass2\"}", sess1.cookie).status);

            // 修改成功返回 200 并签发新 Cookie
            HttpResp changed = httpRaw("POST", base + "/api/admin/password",
                    "{\"oldPassword\":\"OldAdminPass1\",\"newPassword\":\"NewAdminPass2\"}", sess1.cookie);
            assertEquals(200, changed.status);
            assertNotNull(changed.cookie);

            // 旧会话均被吊销，新会话有效
            assertEquals(401, httpRaw("GET", base + "/api/admin/config", null, sess1.cookie).status);
            assertEquals(401, httpRaw("GET", base + "/api/admin/config", null, sess2.cookie).status);
            assertEquals(200, httpRaw("GET", base + "/api/admin/config", null, changed.cookie).status);

            // 旧密码无法登录，新密码可以登录
            assertEquals(401, httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"adminPwd\",\"password\":\"OldAdminPass1\"}", null).status);
            assertEquals(200, httpRaw("POST", base + "/api/admin/login",
                    "{\"username\":\"adminPwd\",\"password\":\"NewAdminPass2\"}", null).status);
        } finally {
            web.stop();
        }
    }

    @Test
    public void testFloodgateUsernameCompatibilityAndConfigPatch() throws Exception {
        // 默认未配置前缀时仅允许标准 Java 用户名
        assertTrue(PasswordUtil.isValidMinecraftUsername("Steve_01"));
        assertFalse(PasswordUtil.isValidMinecraftUsername(".BedrockUser"));
        assertFalse(PasswordUtil.isValidMinecraftUsername(".Alex Steve"));

        // 配置 "." 前缀后，同时兼容标准 Java 玩家与基岩版玩家（含空格）
        assertTrue(PasswordUtil.isValidMinecraftUsername("Steve_01", "."));
        assertTrue(PasswordUtil.isValidMinecraftUsername(".BedrockUser", "."));
        assertTrue(PasswordUtil.isValidMinecraftUsername(".Alex Steve", "."));
        assertFalse(PasswordUtil.isValidMinecraftUsername(".A", "."));
        assertFalse(PasswordUtil.isValidMinecraftUsername(". BadLead", "."));
        assertFalse(PasswordUtil.isValidMinecraftUsername("*WrongPrefix", "."));

        // 配置热更新补丁与非法字符过滤
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("signin.enabled", true);
        PluginSettings patched = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(cfg), new JSONObject().put("floodgatePrefix", "."));
        assertEquals(".", patched.floodgatePrefix);
        assertEquals(".", patched.toEditableJson().getString("floodgatePrefix"));

        PluginSettings sanitized = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(cfg), new JSONObject().put("floodgatePrefix", "bad prefix"));
        assertEquals("", sanitized.floodgatePrefix);

        // 启用 "." 前缀后，基岩版玩家可正常注册、加入白名单与签到
        service.updateSettings(patched);
        Models.UserProfile bedrock = service.registerPlayer(".BedrockUser", "pass1234", "active");
        assertNotNull(bedrock);
        assertEquals(".BedrockUser", bedrock.name);

        assertTrue(service.updateUserStatus(".Alex Steve", "active"));
        Models.SignInResult signRes = service.signIn(".Alex Steve");
        assertTrue(signRes.success);
        assertEquals(10, signRes.pointsEarned);
    }

    @Test
    public void testSubpathAssetCompatibilityAndMaterialIds() throws Exception {
        List<String> itemIds = ItemDeliveryService.listServerItemIds();
        assertTrue(itemIds.contains("minecraft:diamond"));
        assertFalse(itemIds.contains("minecraft:air"));
        for (String id : itemIds) {
            assertFalse("不应包含 LEGACY 材质: " + id, id.toUpperCase().contains("LEGACY_"));
        }

        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("web.enabled", true);
        cfg.set("web.bind-host", "127.0.0.1");
        cfg.set("web.port", port);
        cfg.set("web.admin-path", "/secret-panel");
        service.updateSettings(PluginSettings.fromConfig(BukkitConfigAdapter.wrap(cfg)));

        EmbeddedWebServer web = new EmbeddedWebServer(service, new EmbeddedWebServer.ServerBridge() {
            @Override
            public Models.ServerSnapshot captureServerSnapshot() {
                PluginSettings s = service.getSettings();
                return new Models.ServerSnapshot("TestMC", "1.21", "Test", 0, 20,
                        Collections.<String>emptyList(), s.whitelistMode.name().toLowerCase(),
                        s.shopEnabled, s.signInEnabled, s.couponEnabled, s.leaderboardEnabled,
                        s.webAllowRegistration, "/admin".equals(s.webAdminPath));
            }

            @Override
            public List<String> listServerMaterials() {
                return ItemDeliveryService.listServerItemIds();
            }

            @Override
            public boolean isValidMaterial(String itemId) {
                return ItemDeliveryService.resolveMaterial(itemId) != null;
            }

            @Override
            public void triggerDeliveryIfOnline(String playerName) {
            }

            @Override
            public PluginSettings updateConfigFromWeb(JSONObject patch) {
                PluginSettings next = PluginSettings.applyWebPatch(BukkitConfigAdapter.wrap(cfg), patch);
                service.updateSettings(next);
                return next;
            }
        }, Logger.getLogger("test-compat"));

        web.start();
        try {
            String base = "http://127.0.0.1:" + port;
            assertEquals(200, httpRaw("GET", base + "/theme.css", null, null).status);
            assertEquals(200, httpRaw("GET", base + "/secret-panel/theme.css", null, null).status);
            assertEquals(200, httpRaw("GET", base + "/secret-panel/admin.css", null, null).status);
            assertEquals(200, httpRaw("GET", base + "/vendor/fontawesome/webfonts/fa-solid-900.woff2", null, null).status);

            HttpResp pubCfgResp = httpRaw("GET", base + "/api/public-config", null, null);
            assertEquals(200, pubCfgResp.status);
            assertTrue(new JSONObject(pubCfgResp.body).has("announcement"));

            HttpResp indexResp = httpRaw("GET", base + "/", null, null);
            assertEquals(200, indexResp.status);
            assertTrue(indexResp.body.contains("href=\"theme.css\""));
            assertTrue(indexResp.body.contains("src=\"player.js\""));
            assertFalse(indexResp.body.contains("href=\"admin\""));
            assertFalse(indexResp.body.contains("secret-panel"));

            HttpResp adminResp = httpRaw("GET", base + "/secret-panel/", null, null);
            assertEquals(200, adminResp.status);
            assertTrue(adminResp.body.contains("href=\"theme.css\""));
            assertTrue(adminResp.body.contains("src=\"admin.js\""));
            assertFalse(adminResp.body.contains("??"));
        } finally {
            web.stop();
        }
    }

    private static final class HttpResp {
        final int status;
        final String body;
        final String cookie;
        final String csp;

        HttpResp(int status, String body, String cookie, String csp) {
            this.status = status;
            this.body = body;
            this.cookie = cookie;
            this.csp = csp;
        }
    }

    private static JSONObject httpJson(String method, String url, String body, String cookie) throws Exception {
        return new JSONObject(httpRaw(method, url, body, cookie).body);
    }

    private static HttpResp httpRaw(String method, String url, String body, String cookie) throws Exception {
        return httpRaw(method, url, body, cookie, null);
    }

    private static HttpResp httpRaw(String method, String url, String body, String cookie,
                                    Map<String, String> extraHeaders) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (cookie != null) {
            conn.setRequestProperty("Cookie", cookie);
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            in.close();
        }
        String setCookie = conn.getHeaderField("Set-Cookie");
        String cookieVal = setCookie == null ? null : setCookie.split(";")[0];
        String csp = conn.getHeaderField("Content-Security-Policy");
        return new HttpResp(code, new String(out.toByteArray(), StandardCharsets.UTF_8), cookieVal, csp);
    }

    private static int rawSocketPostStatus(int port, String path, String extraHeaders, String body) throws Exception {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            String req = "POST " + path + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1:" + port + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + bodyBytes.length + "\r\n"
                    + "Connection: close\r\n"
                    + extraHeaders
                    + "\r\n";
            OutputStream os = socket.getOutputStream();
            os.write(req.getBytes(StandardCharsets.US_ASCII));
            os.write(bodyBytes);
            os.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            assertNotNull(statusLine);
            String[] parts = statusLine.split(" ");
            return Integer.parseInt(parts[1]);
        }
    }
}

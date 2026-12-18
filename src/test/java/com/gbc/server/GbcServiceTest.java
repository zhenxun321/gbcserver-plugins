package com.gbc.server;

import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.service.GbcService;
import com.gbc.server.storage.DatabaseManager;
import com.gbc.server.web.EmbeddedWebServer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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
        PluginSettings defaults = PluginSettings.fromConfig(new YamlConfiguration());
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
        service.updateSettings(PluginSettings.fromConfig(cfg));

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
        service.updateSettings(PluginSettings.fromConfig(cfg));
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
                PluginSettings next = PluginSettings.applyWebPatch(cfg, patch);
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

            // 玩家注册、登录、签到与购买
            JSONObject reg = httpJson("POST", base + "/api/auth/register",
                    "{\"username\":\"WebUser1\",\"password\":\"pass1234\"}", null);
            assertTrue(reg.getBoolean("success"));

            HttpResp loginResp = httpRaw("POST", base + "/api/auth/login",
                    "{\"username\":\"WebUser1\",\"password\":\"pass1234\"}", null);
            assertEquals(200, loginResp.status);
            assertNotNull(loginResp.cookie);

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

    private static final class HttpResp {
        final int status;
        final String body;
        final String cookie;

        HttpResp(int status, String body, String cookie) {
            this.status = status;
            this.body = body;
            this.cookie = cookie;
        }
    }

    private static JSONObject httpJson(String method, String url, String body, String cookie) throws Exception {
        return new JSONObject(httpRaw(method, url, body, cookie).body);
    }

    private static HttpResp httpRaw(String method, String url, String body, String cookie) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (cookie != null) {
            conn.setRequestProperty("Cookie", cookie);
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
        return new HttpResp(code, new String(out.toByteArray(), StandardCharsets.UTF_8), cookieVal);
    }
}

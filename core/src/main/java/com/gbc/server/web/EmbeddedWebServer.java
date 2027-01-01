package com.gbc.server.web;

import com.gbc.server.config.PluginSettings;
import com.gbc.server.model.Models;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.PasswordUtil;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 基于 JDK 内置 HttpServer 的轻量内嵌 Web 门户（零额外 Web 框架依赖）。
 * 轻量便携版默认仅启用白名单登录与实时状态，其他扩展模块可在 Web 管理端随时开关。
 */
public final class EmbeddedWebServer {
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_FAILURE_ENTRIES = 4096;
    private static final int MAX_SESSION_ENTRIES = 4096;
    private static final int MAX_SESSIONS_PER_PRINCIPAL = 5;
    private static final long PRUNE_INTERVAL_MS = 60_000L;
    private static final int HTTP_CORE_THREADS = 4;
    private static final int HTTP_MAX_THREADS = 16;
    private static final int HTTP_QUEUE_CAPACITY = 64;
    private static final String DEFAULT_MAX_REQ_TIME_SECONDS = "15";
    private static final String DEFAULT_MAX_RSP_TIME_SECONDS = "30";
    private static final String PLAYER_COOKIE = "gbc_player_session";
    private static final String ADMIN_COOKIE = "gbc_admin_session";

    private static final Map<String, String> STATIC_ASSETS = createStaticAssets();

    private static Map<String, String> createStaticAssets() {
        Map<String, String> map = new HashMap<>();
        map.put("/theme.css", "text/css; charset=utf-8");
        map.put("/material.css", "text/css; charset=utf-8");
        map.put("/shell-layout.css", "text/css; charset=utf-8");
        map.put("/system-redesign.css", "text/css; charset=utf-8");
        map.put("/visual-polish.css", "text/css; charset=utf-8");
        map.put("/interaction-effects.css", "text/css; charset=utf-8");
        map.put("/admin.css", "text/css; charset=utf-8");
        map.put("/theme.js", "application/javascript; charset=utf-8");
        map.put("/interaction-effects.js", "application/javascript; charset=utf-8");
        map.put("/i18n.js", "application/javascript; charset=utf-8");
        map.put("/i18n-player.js", "application/javascript; charset=utf-8");
        map.put("/i18n-admin.js", "application/javascript; charset=utf-8");
        map.put("/player.js", "application/javascript; charset=utf-8");
        map.put("/admin.js", "application/javascript; charset=utf-8");
        map.put("/images/logo.png", "image/png");
        map.put("/images/default_item.png", "image/png");
        map.put("/vendor/fontawesome/css/fontawesome.min.css", "text/css; charset=utf-8");
        map.put("/vendor/fontawesome/css/solid.min.css", "text/css; charset=utf-8");
        map.put("/vendor/fontawesome/webfonts/fa-solid-900.woff2", "font/woff2");
        return Collections.unmodifiableMap(map);
    }

    static {
        // 在 JDK HttpServer ServerConfig 静态初始化前设置默认防慢速连接超时（尊重用户手动传入的 JVM 参数）
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", DEFAULT_MAX_REQ_TIME_SECONDS);
        }
        if (System.getProperty("sun.net.httpserver.maxRspTime") == null) {
            System.setProperty("sun.net.httpserver.maxRspTime", DEFAULT_MAX_RSP_TIME_SECONDS);
        }
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
    }

    public interface ServerBridge {
        Models.ServerSnapshot captureServerSnapshot();
        List<String> listServerMaterials();
        boolean isValidMaterial(String itemId);
        void triggerDeliveryIfOnline(String playerName);
        PluginSettings updateConfigFromWeb(JSONObject patch);
    }

    private static final class SessionInfo {
        final String principal;
        final long expiresAt;

        SessionInfo(String principal, long expiresAt) {
            this.principal = principal;
            this.expiresAt = expiresAt;
        }
    }

    private static final class FailureWindow {
        int count;
        long lockedUntil;
        long lastTouchedAt;
    }

    private final GbcService service;
    private final ServerBridge bridge;
    private final Logger logger;

    private final Map<String, SessionInfo> playerSessions = new ConcurrentHashMap<>();
    private final Map<String, SessionInfo> adminSessions = new ConcurrentHashMap<>();
    private final Map<String, FailureWindow> loginFailures = new ConcurrentHashMap<>();
    private volatile long lastPruneAt = 0L;

    private HttpServer httpServer;
    private ExecutorService executor;
    private String boundHost;
    private int boundPort;

    public EmbeddedWebServer(GbcService service, ServerBridge bridge, Logger logger) {
        this.service = service;
        this.bridge = bridge;
        this.logger = logger;
    }

    public synchronized void start() throws IOException {
        PluginSettings s = service.getSettings();
        if (!s.webEnabled) {
            return;
        }
        stop();
        InetSocketAddress addr = new InetSocketAddress(s.webBindHost, s.webPort);
        HttpServer server = HttpServer.create(addr, 64);
        final AtomicInteger threadIdx = new AtomicInteger(1);
        ExecutorService pool = new ThreadPoolExecutor(
                HTTP_CORE_THREADS,
                HTTP_MAX_THREADS,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(HTTP_QUEUE_CAPACITY),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "GBC-Web-" + threadIdx.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    }
                },
                new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(pool);
        server.createContext("/", new RootHandler());
        server.start();

        this.httpServer = server;
        this.executor = pool;
        this.boundHost = s.webBindHost;
        this.boundPort = server.getAddress().getPort();
        logger.info("GBC 内嵌 Web 服务已启动: http://" + boundHost + ":" + boundPort
                + " （管理面板: " + s.webAdminPath + "）");
    }

    public synchronized void stop() {
        if (httpServer != null) {
            httpServer.stop(1);
            httpServer = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public synchronized boolean isRunning() {
        return httpServer != null;
    }

    public synchronized boolean isListeningOn(String host, int port) {
        return httpServer != null && boundHost != null && boundHost.equals(host) && boundPort == port;
    }

    public synchronized int getBoundPort() {
        return boundPort;
    }

    public void invalidatePlayerSessions(String username) {
        String key = PasswordUtil.normalizeNameKey(username);
        if (key.isEmpty()) {
            return;
        }
        for (Map.Entry<String, SessionInfo> entry : playerSessions.entrySet()) {
            SessionInfo info = entry.getValue();
            if (info != null && PasswordUtil.normalizeNameKey(info.principal).equals(key)) {
                playerSessions.remove(entry.getKey());
            }
        }
    }

    public void invalidateAllAdminSessions() {
        adminSessions.clear();
    }

    private final class RootHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                dispatch(exchange);
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Web 请求处理异常: " + exchange.getRequestURI(), ex);
                sendJson(exchange, 500, errorJson("服务器内部错误"));
            } finally {
                exchange.close();
            }
        }
    }

    private void dispatch(HttpExchange ex) throws IOException, SQLException {
        String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
        String path = ex.getRequestURI().getPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        PluginSettings settings = service.getSettings();
        pruneStateMapsIfNeeded();

        // 静态页面与样式
        if ("GET".equals(method)) {
            if ("/".equals(path) || "/index.html".equals(path) || "/login.html".equals(path)) {
                sendStaticResource(ex, "/web/index.html", "text/html; charset=utf-8", false);
                return;
            }
            if (path.equals(settings.webAdminPath) || path.equals(settings.webAdminPath + "/")) {
                sendStaticResource(ex, "/web/admin.html", "text/html; charset=utf-8", false);
                return;
            }
            if (trySendStaticAsset(ex, path, settings.webAdminPath)) {
                return;
            }
        }

        // 对所有 POST 写接口执行同源 CSRF 校验
        if ("POST".equals(method) && !isSameOriginAllowed(ex)) {
            sendJson(ex, 403, errorJson("跨站请求已被拒绝"));
            return;
        }

        // 公共 API
        if ("/api/public-config".equals(path) && "GET".equals(method)) {
            handlePublicConfig(ex);
            return;
        }
        if ("/api/status".equals(path) && "GET".equals(method)) {
            handleServerStatus(ex);
            return;
        }
        if ("/api/leaderboard".equals(path) && "GET".equals(method)) {
            handleLeaderboard(ex);
            return;
        }
        if ("/api/shop/items".equals(path) && "GET".equals(method)) {
            handleShopItems(ex);
            return;
        }

        // 玩家认证与功能 API
        if ("/api/auth/register".equals(path) && "POST".equals(method)) {
            handlePlayerRegister(ex);
            return;
        }
        if ("/api/auth/login".equals(path) && "POST".equals(method)) {
            handlePlayerLogin(ex);
            return;
        }
        if ("/api/auth/logout".equals(path) && "POST".equals(method)) {
            handleLogout(ex, PLAYER_COOKIE, playerSessions);
            return;
        }
        if ("/api/auth/password".equals(path) && "POST".equals(method)) {
            handlePlayerPasswordChange(ex);
            return;
        }
        if ("/api/player/me".equals(path) && "GET".equals(method)) {
            handlePlayerMe(ex);
            return;
        }
        if ("/api/player/refresh-auth".equals(path) && "POST".equals(method)) {
            handlePlayerRefreshAuth(ex);
            return;
        }
        if ("/api/player/sign".equals(path) && "POST".equals(method)) {
            handlePlayerSign(ex);
            return;
        }
        if ("/api/player/sign-history".equals(path) && "GET".equals(method)) {
            handlePlayerSignHistory(ex);
            return;
        }
        if ("/api/shop/purchase".equals(path) && "POST".equals(method)) {
            handleShopPurchase(ex);
            return;
        }
        if ("/api/coupon/redeem".equals(path) && "POST".equals(method)) {
            handleCouponRedeem(ex);
            return;
        }

        // 管理员 API
        if ("/api/admin/status".equals(path) && "GET".equals(method)) {
            handleAdminStatus(ex);
            return;
        }
        if ("/api/admin/setup".equals(path) && "POST".equals(method)) {
            handleAdminSetup(ex);
            return;
        }
        if ("/api/admin/login".equals(path) && "POST".equals(method)) {
            handleAdminLogin(ex);
            return;
        }
        if ("/api/admin/logout".equals(path) && "POST".equals(method)) {
            handleLogout(ex, ADMIN_COOKIE, adminSessions);
            return;
        }
        if (path.startsWith("/api/admin/")) {
            String adminUser = requireSession(ex, ADMIN_COOKIE, adminSessions);
            if (adminUser == null) {
                sendJson(ex, 401, errorJson("请先登录管理员账号"));
                return;
            }
            if ("/api/admin/overview".equals(path) && "GET".equals(method)) {
                handleAdminOverview(ex);
                return;
            }
            if ("/api/admin/config".equals(path) && "GET".equals(method)) {
                JSONObject res = new JSONObject();
                res.put("success", true);
                res.put("config", service.getSettings().toEditableJson());
                sendJson(ex, 200, res);
                return;
            }
            if ("/api/admin/config".equals(path) && "POST".equals(method)) {
                handleAdminUpdateConfig(ex);
                return;
            }
            if ("/api/admin/password".equals(path) && "POST".equals(method)) {
                handleAdminPasswordChange(ex, adminUser);
                return;
            }
            if ("/api/admin/users".equals(path) && "GET".equals(method)) {
                handleAdminListUsers(ex);
                return;
            }
            if ("/api/admin/users/action".equals(path) && "POST".equals(method)) {
                handleAdminUserAction(ex);
                return;
            }
            if ("/api/admin/shop".equals(path) && "GET".equals(method)) {
                handleAdminListShop(ex);
                return;
            }
            if ("/api/admin/shop".equals(path) && "POST".equals(method)) {
                handleAdminAddShop(ex);
                return;
            }
            if ("/api/admin/shop/update".equals(path) && "POST".equals(method)) {
                handleAdminUpdateShop(ex);
                return;
            }
            if ("/api/admin/shop/delete".equals(path) && "POST".equals(method)) {
                handleAdminDeleteShop(ex);
                return;
            }
            if ("/api/admin/coupons".equals(path) && "GET".equals(method)) {
                handleAdminListCoupons(ex);
                return;
            }
            if ("/api/admin/coupons".equals(path) && "POST".equals(method)) {
                handleAdminCreateCoupon(ex);
                return;
            }
            if ("/api/admin/coupons/delete".equals(path) && "POST".equals(method)) {
                handleAdminDeleteCoupon(ex);
                return;
            }
            if ("/api/admin/materials".equals(path) && "GET".equals(method)) {
                JSONObject res = new JSONObject();
                res.put("success", true);
                res.put("items", new JSONArray(bridge.listServerMaterials()));
                sendJson(ex, 200, res);
                return;
            }
        }

        sendJson(ex, 404, errorJson("接口或页面不存在"));
    }

    // ==================== 公共与玩家接口实现 ====================

    private void handlePublicConfig(HttpExchange ex) throws IOException {
        JSONObject res = service.getSettings().toPublicConfigJson();
        res.put("success", true);
        sendJson(ex, 200, res);
    }

    private void handleServerStatus(HttpExchange ex) throws IOException {
        Models.ServerSnapshot snap = bridge.captureServerSnapshot();
        JSONObject res = snap.toJson();
        res.put("success", true);
        sendJson(ex, 200, res);
    }

    private void handleLeaderboard(HttpExchange ex) throws IOException, SQLException {
        if (!service.getSettings().leaderboardEnabled) {
            sendJson(ex, 403, errorJson("排行榜功能未启用（可在 config.yml 或 Web 管理端开启）"));
            return;
        }
        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        String sort = q.containsKey("sort") ? q.get("sort") : "points";
        List<Models.LeaderboardEntry> list = service.getLeaderboard(sort, 20);
        JSONArray arr = new JSONArray();
        for (Models.LeaderboardEntry e : list) {
            arr.put(e.toJson());
        }
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("sort", sort);
        res.put("entries", arr);
        sendJson(ex, 200, res);
    }

    private void handleShopItems(HttpExchange ex) throws IOException, SQLException {
        if (!service.getSettings().shopEnabled) {
            sendJson(ex, 403, errorJson("积分商城模块未启用（可在 config.yml 或 Web 管理端开启）"));
            return;
        }
        handleAdminListShop(ex);
    }

    private void handleAdminListShop(HttpExchange ex) throws IOException, SQLException {
        List<Models.ShopItem> items = service.listShopItems();
        JSONArray arr = new JSONArray();
        for (Models.ShopItem item : items) {
            arr.put(item.toJson());
        }
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("enabled", service.getSettings().shopEnabled);
        res.put("items", arr);
        sendJson(ex, 200, res);
    }

    private void handlePlayerRegister(HttpExchange ex) throws IOException, SQLException {
        if (!service.getSettings().webAllowRegistration) {
            sendJson(ex, 403, errorJson("服务器当前未开放网页自助注册"));
            return;
        }
        String ip = clientIp(ex);
        if (isLockedOut("reg:" + ip)) {
            sendJson(ex, 429, errorJson("操作过于频繁，请稍后再试"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String username = body.optString("username", "").trim();
        String password = body.optString("password", "");
        try {
            boolean requireActivation = service.getSettings().webRequireActivation;
            String initialStatus = requireActivation ? "inactive" : "active";
            Models.UserProfile profile = service.registerPlayer(username, password, initialStatus);
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("requireActivation", requireActivation);
            res.put("message", requireActivation ? "注册成功，请等待管理员激活后登录" : "注册成功，请登录");
            res.put("user", profile.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException | IllegalStateException ex2) {
            recordFailure("reg:" + ip);
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private void handlePlayerLogin(HttpExchange ex) throws IOException, SQLException {
        String ip = clientIp(ex);
        String lockKey = "player:" + ip;
        if (isLockedOut(lockKey)) {
            sendJson(ex, 429, errorJson("登录失败次数过多，请稍后再试"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String username = body.optString("username", "").trim();
        String password = body.optString("password", "");
        String userLockKey = username.isEmpty() ? null : ("player-user:" + PasswordUtil.normalizeNameKey(username));
        if (userLockKey != null && isLockedOut(userLockKey)) {
            sendJson(ex, 429, errorJson("该账号登录失败次数过多，请稍后再试"));
            return;
        }
        try {
            Models.UserProfile profile = service.authenticateWebPlayer(username, password);
            if (profile == null) {
                recordFailure(lockKey);
                if (userLockKey != null) {
                    recordFailure(userLockKey);
                }
                sendJson(ex, 401, errorJson("用户名或密码错误"));
                return;
            }
            clearFailure(lockKey);
            if (userLockKey != null) {
                clearFailure(userLockKey);
            }
            String token = PasswordUtil.randomToken(32);
            long ttlMs = service.getSettings().webPlayerSessionMs;
            putSessionBounded(playerSessions, token, new SessionInfo(profile.name, System.currentTimeMillis() + ttlMs));
            setSessionCookie(ex, PLAYER_COOKIE, token, (int) (ttlMs / 1000L));

            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "登录成功");
            res.put("user", profile.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalStateException ex2) {
            sendJson(ex, 403, errorJson(ex2.getMessage()));
        }
    }

    private void handlePlayerMe(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("未登录"));
            return;
        }
        Models.UserProfile profile = service.getUserByName(playerName);
        if (profile == null || "banned".equals(profile.status)) {
            invalidatePlayerSessions(playerName);
            setSessionCookie(ex, PLAYER_COOKIE, "", 0);
            sendJson(ex, 401, errorJson(profile == null ? "账号不存在" : "该账号已被封禁"));
            return;
        }
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("user", profile.toJson());
        sendJson(ex, 200, res);
    }

    private void handlePlayerRefreshAuth(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        try {
            Models.UserProfile profile = service.refreshPlayerWebAuth(playerName);
            if (profile == null) {
                invalidatePlayerSessions(playerName);
                setSessionCookie(ex, PLAYER_COOKIE, "", 0);
                sendJson(ex, 401, errorJson("账号不存在"));
                return;
            }
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "进服白名单授权已刷新");
            res.put("user", profile.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalStateException ex2) {
            sendJson(ex, 403, errorJson(ex2.getMessage()));
        }
    }

    private void handlePlayerSign(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        Models.SignInResult result = service.signIn(playerName);
        sendJson(ex, result.success ? 200 : 400, result.toJson());
    }

    private void handlePlayerSignHistory(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        List<String> dates = service.getSignHistory(playerName, 31);
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("dates", new JSONArray(dates));
        sendJson(ex, 200, res);
    }

    private void handleShopPurchase(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String itemId = body.optString("itemId", "").trim();
        Models.PurchaseResult result = service.purchaseShopItem(playerName, itemId);
        if (result.success) {
            bridge.triggerDeliveryIfOnline(playerName);
        }
        JSONObject res = new JSONObject();
        res.put("success", result.success);
        res.put("message", result.message);
        res.put("remainingPoints", result.remainingPoints);
        sendJson(ex, result.success ? 200 : 400, res);
    }

    private void handleCouponRedeem(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String code = body.optString("code", "").trim();
        Models.RedeemResult result = service.redeemCoupon(playerName, code);
        if (result.success) {
            bridge.triggerDeliveryIfOnline(playerName);
        }
        JSONObject res = new JSONObject();
        res.put("success", result.success);
        res.put("message", result.success ? "兑换成功！物品将立即发放（离线则下次进服自动领取）。" : result.message);
        sendJson(ex, result.success ? 200 : 400, res);
    }

    private void handlePlayerPasswordChange(HttpExchange ex) throws IOException, SQLException {
        String playerName = requireSession(ex, PLAYER_COOKIE, playerSessions);
        if (playerName == null) {
            sendJson(ex, 401, errorJson("请先登录"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String oldPass = body.optString("oldPassword", "");
        String newPass = body.optString("newPassword", "");
        try {
            boolean ok = service.changePlayerPassword(playerName, oldPass, newPass);
            if (!ok) {
                sendJson(ex, 400, errorJson("原密码不正确"));
                return;
            }
            // 修改密码后吊销所有旧会话，并为当前会话签发新令牌
            invalidatePlayerSessions(playerName);
            String nextToken = PasswordUtil.randomToken(32);
            long ttlMs = service.getSettings().webPlayerSessionMs;
            putSessionBounded(playerSessions, nextToken, new SessionInfo(playerName, System.currentTimeMillis() + ttlMs));
            setSessionCookie(ex, PLAYER_COOKIE, nextToken, (int) (ttlMs / 1000L));

            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "密码修改成功");
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    // ==================== 管理员接口实现 ====================

    private void handleAdminStatus(HttpExchange ex) throws IOException, SQLException {
        boolean configured = service.hasAdminUser();
        String loggedIn = requireSession(ex, ADMIN_COOKIE, adminSessions);
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("configured", configured);
        res.put("authenticated", loggedIn != null);
        res.put("username", loggedIn == null ? "" : loggedIn);
        res.put("serverName", service.getSettings().serverName);
        sendJson(ex, 200, res);
    }

    private void handleAdminSetup(HttpExchange ex) throws IOException, SQLException {
        if (service.hasAdminUser()) {
            sendJson(ex, 403, errorJson("管理员账号已初始化，如需重置请在服务器控制台执行 /gbc admin webpass"));
            return;
        }
        if (service.getSettings().webTrustProxyHeaders || hasProxyHeaders(ex)) {
            sendJson(ex, 403, errorJson("检测到反向代理配置或代理请求头，为防止公网抢注，请在服务端控制台执行 /gbc admin webpass <用户名> <密码>"));
            return;
        }
        InetAddress remote = ex.getRemoteAddress() == null ? null : ex.getRemoteAddress().getAddress();
        if (remote == null || !remote.isLoopbackAddress()) {
            sendJson(ex, 403, errorJson("首次初始化仅允许本机连接；远程部署请在服务器控制台执行 /gbc admin webpass <用户名> <密码>"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String username = body.optString("username", "").trim();
        String password = body.optString("password", "");
        try {
            service.setAdminAccount(username, password);
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "管理员初始化成功，请登录");
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private void handleAdminLogin(HttpExchange ex) throws IOException, SQLException {
        String ip = clientIp(ex);
        String lockKey = "admin:" + ip;
        if (isLockedOut(lockKey)) {
            sendJson(ex, 429, errorJson("管理员登录失败次数过多，请稍后再试"));
            return;
        }
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String username = body.optString("username", "").trim();
        String password = body.optString("password", "");
        String userLockKey = username.isEmpty() ? null : ("admin-user:" + username.toLowerCase(Locale.ROOT));
        if (userLockKey != null && isLockedOut(userLockKey)) {
            sendJson(ex, 429, errorJson("管理员账号登录失败次数过多，请稍后再试"));
            return;
        }
        if (!service.verifyAdminLogin(username, password)) {
            recordFailure(lockKey);
            if (userLockKey != null) {
                recordFailure(userLockKey);
            }
            sendJson(ex, 401, errorJson("管理员账号或密码错误"));
            return;
        }
        clearFailure(lockKey);
        if (userLockKey != null) {
            clearFailure(userLockKey);
        }
        String token = PasswordUtil.randomToken(32);
        long ttlMs = service.getSettings().webAdminSessionMs;
        putSessionBounded(adminSessions, token, new SessionInfo(username, System.currentTimeMillis() + ttlMs));
        setSessionCookie(ex, ADMIN_COOKIE, token, (int) (ttlMs / 1000L));
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("username", username);
        sendJson(ex, 200, res);
    }

    private void handleAdminUpdateConfig(HttpExchange ex) throws IOException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        PluginSettings updated = bridge.updateConfigFromWeb(body);
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("message", "配置已保存到 config.yml 并立即生效");
        res.put("config", updated.toEditableJson());
        sendJson(ex, 200, res);
    }

    private void handleAdminPasswordChange(HttpExchange ex, String adminUser) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String oldPass = body.optString("oldPassword", "");
        String newPass = body.optString("newPassword", "");
        try {
            boolean ok = service.changeAdminPassword(adminUser, oldPass, newPass);
            if (!ok) {
                sendJson(ex, 400, errorJson("原密码不正确"));
                return;
            }
            // 修改管理员密码后吊销所有旧管理会话，并为当前会话签发新令牌
            invalidateAllAdminSessions();
            String nextToken = PasswordUtil.randomToken(32);
            long ttlMs = service.getSettings().webAdminSessionMs;
            putSessionBounded(adminSessions, nextToken, new SessionInfo(adminUser, System.currentTimeMillis() + ttlMs));
            setSessionCookie(ex, ADMIN_COOKIE, nextToken, (int) (ttlMs / 1000L));

            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "管理员密码修改成功");
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private static int parseQueryInt(Map<String, String> q, String key, int def, int min, int max) {
        String raw = q.get(key);
        if (raw == null || raw.trim().isEmpty()) {
            return def;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, val));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private void handleAdminOverview(HttpExchange ex) throws IOException, SQLException {
        Models.OverviewStats stats = service.getOverviewStats();
        Models.ServerSnapshot snap = bridge.captureServerSnapshot();
        JSONObject res = stats.toJson();
        res.put("success", true);
        res.put("onlinePlayers", snap.onlinePlayers);
        res.put("maxPlayers", snap.maxPlayers);
        res.put("serverName", snap.serverName);
        res.put("serverVersion", snap.version);
        res.put("storageBackend", service.getRepository().getBackendName());
        res.put("storageLocation", service.getRepository().getStorageLocation());
        sendJson(ex, 200, res);
    }

    private void handleAdminListUsers(HttpExchange ex) throws IOException, SQLException {
        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        int limit = parseQueryInt(q, "limit", 100, 1, 500);
        int offset = parseQueryInt(q, "offset", 0, 0, Integer.MAX_VALUE);
        String query = q.get("q");
        String status = q.get("status");
        boolean hasFilter = (query != null && !query.trim().isEmpty())
                || (status != null && !status.trim().isEmpty() && !"all".equalsIgnoreCase(status.trim()));
        List<Models.UserProfile> users = hasFilter
                ? service.listUsersFiltered(query, status, limit, offset)
                : service.listUsersPage(limit, offset);
        int total = hasFilter
                ? service.countUsersFiltered(query, status)
                : service.countUsers();
        JSONArray arr = new JSONArray();
        for (Models.UserProfile u : users) {
            arr.put(u.toJson());
        }
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("users", arr);
        res.put("total", total);
        res.put("limit", limit);
        res.put("offset", offset);
        sendJson(ex, 200, res);
    }

    private void handleAdminUserAction(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String action = body.optString("action", "").trim().toLowerCase(Locale.ROOT);
        String username = body.optString("username", "").trim();
        try {
            if ("create".equals(action)) {
                String password = body.optString("password", "");
                if (password.isEmpty()) {
                    if (!service.updateUserStatus(username, "active")) {
                        sendJson(ex, 400, errorJson("用户名无效（需为 3-16 位字母、数字或下划线）"));
                        return;
                    }
                } else {
                    service.registerPlayer(username, password, "active");
                }
            } else if ("activate".equals(action) || "unban".equals(action)) {
                if (!service.updateUserStatus(username, "active")) {
                    sendJson(ex, 404, errorJson("玩家不存在或用户名无效"));
                    return;
                }
            } else if ("ban".equals(action)) {
                if (!service.updateUserStatus(username, "banned")) {
                    sendJson(ex, 404, errorJson("玩家不存在"));
                    return;
                }
                invalidatePlayerSessions(username);
            } else if ("delete".equals(action)) {
                if (!service.deleteUser(username)) {
                    sendJson(ex, 404, errorJson("玩家不存在"));
                    return;
                }
                invalidatePlayerSessions(username);
            } else if ("points".equals(action)) {
                int delta = body.optInt("amount", 0);
                boolean absolute = body.optBoolean("absolute", false);
                if (service.adjustPoints(username, delta, absolute) == null) {
                    sendJson(ex, 404, errorJson("玩家不存在"));
                    return;
                }
            } else if ("password".equals(action)) {
                service.setPlayerPassword(username, body.optString("password", ""));
                invalidatePlayerSessions(username);
            } else {
                sendJson(ex, 400, errorJson("不支持的操作类型"));
                return;
            }
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "操作已生效");
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException | IllegalStateException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private void handleAdminAddShop(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String name = body.optString("name", "").trim();
        String itemId = body.optString("itemId", "").trim();
        int amount = body.optInt("amount", 1);
        int points = body.optInt("points", 10);
        String desc = body.optString("description", "").trim();
        Integer stock = body.isNull("stock") || body.optString("stock", "").trim().isEmpty()
                ? null : body.optInt("stock", 0);

        if (!bridge.isValidMaterial(itemId)) {
            sendJson(ex, 400, errorJson("当前服务端无法识别物品 ID: " + itemId));
            return;
        }
        try {
            Models.ShopItem created = service.addShopItem(name, itemId, amount, points, stock, desc);
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("item", created.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private void handleAdminUpdateShop(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String id = body.optString("id", "").trim();
        String name = body.optString("name", "").trim();
        String itemId = body.optString("itemId", "").trim();
        int amount = body.optInt("amount", 1);
        int points = body.optInt("points", 10);
        String desc = body.optString("description", "").trim();
        Integer stock = body.isNull("stock") || body.optString("stock", "").trim().isEmpty()
                ? null : body.optInt("stock", 0);

        if (!bridge.isValidMaterial(itemId)) {
            sendJson(ex, 400, errorJson("当前服务端无法识别物品 ID: " + itemId));
            return;
        }
        try {
            Models.ShopItem updated = service.updateShopItem(id, name, itemId, amount, points, stock, desc);
            if (updated == null) {
                sendJson(ex, 404, errorJson("商品不存在"));
                return;
            }
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("message", "商品已更新");
            res.put("item", updated.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        }
    }

    private void handleAdminDeleteShop(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        boolean deleted = service.deleteShopItem(body.optString("id", "").trim());
        JSONObject res = new JSONObject();
        res.put("success", deleted);
        res.put("message", deleted ? "已下架商品" : "商品不存在");
        sendJson(ex, deleted ? 200 : 404, res);
    }

    private void handleAdminListCoupons(HttpExchange ex) throws IOException, SQLException {
        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        int limit = parseQueryInt(q, "limit", 100, 1, 300);
        int offset = parseQueryInt(q, "offset", 0, 0, Integer.MAX_VALUE);
        List<Models.CouponRecord> list = service.listCouponsPage(limit, offset);
        int total = service.countCoupons();
        JSONArray arr = new JSONArray();
        for (Models.CouponRecord c : list) {
            arr.put(c.toJson());
        }
        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("coupons", arr);
        res.put("total", total);
        res.put("limit", limit);
        res.put("offset", offset);
        sendJson(ex, 200, res);
    }

    private void handleAdminCreateCoupon(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        String customCode = body.optString("code", "").trim();
        String designated = body.optString("designatedPlayer", "").trim();
        int validDays = body.optInt("validDays", 30);
        boolean oneTime = body.optBoolean("oneTimeUse", true);

        List<Models.CouponReward> rewards = new ArrayList<>();
        JSONArray itemsArr = body.optJSONArray("items");
        if (itemsArr != null && itemsArr.length() > 0) {
            for (int i = 0; i < itemsArr.length(); i++) {
                JSONObject it = itemsArr.optJSONObject(i);
                if (it == null) {
                    sendJson(ex, 400, errorJson("items 数组元素格式错误"));
                    return;
                }
                String iid = it.optString("itemId", "").trim();
                int amt = it.optInt("amount", 1);
                if (!bridge.isValidMaterial(iid)) {
                    sendJson(ex, 400, errorJson("无法识别物品 ID: " + iid));
                    return;
                }
                rewards.add(new Models.CouponReward(iid, amt));
            }
        } else {
            String iid = body.optString("itemId", "").trim();
            int amt = body.optInt("amount", 1);
            if (!bridge.isValidMaterial(iid)) {
                sendJson(ex, 400, errorJson("无法识别物品 ID: " + iid));
                return;
            }
            rewards.add(new Models.CouponReward(iid, amt));
        }

        try {
            Models.CouponRecord created = service.createCoupon(customCode, rewards, designated, validDays, oneTime);
            JSONObject res = new JSONObject();
            res.put("success", true);
            res.put("coupon", created.toJson());
            sendJson(ex, 200, res);
        } catch (IllegalArgumentException ex2) {
            sendJson(ex, 400, errorJson(ex2.getMessage()));
        } catch (SQLException ex2) {
            sendJson(ex, 400, errorJson("生成失败（兑换码可能已存在）"));
        }
    }

    private void handleAdminDeleteCoupon(HttpExchange ex) throws IOException, SQLException {
        JSONObject body = readJsonBody(ex);
        if (body == null) {
            sendJson(ex, 400, errorJson("请求体格式错误"));
            return;
        }
        boolean deleted = service.deleteCoupon(body.optString("code", "").trim());
        JSONObject res = new JSONObject();
        res.put("success", deleted);
        res.put("message", deleted ? "已删除兑换码" : "兑换码不存在");
        sendJson(ex, deleted ? 200 : 404, res);
    }

    private void handleLogout(HttpExchange ex, String cookieName, Map<String, SessionInfo> store) throws IOException {
        String token = readCookie(ex, cookieName);
        if (token != null) {
            SessionInfo removed = store.remove(token);
            if (removed != null && store == playerSessions) {
                try {
                    service.clearPlayerWebAuth(removed.principal);
                } catch (SQLException ignored) {
                    // 登出仍继续清理浏览器 Cookie
                }
            }
        }
        setSessionCookie(ex, cookieName, "", 0);
        JSONObject res = new JSONObject();
        res.put("success", true);
        sendJson(ex, 200, res);
    }

    // ==================== HTTP / 安全辅助 ====================

    private String requireSession(HttpExchange ex, String cookieName, Map<String, SessionInfo> store) {
        String token = readCookie(ex, cookieName);
        if (token == null || token.isEmpty()) {
            return null;
        }
        SessionInfo info = store.get(token);
        if (info == null) {
            return null;
        }
        if (info.expiresAt <= System.currentTimeMillis()) {
            store.remove(token);
            return null;
        }
        return info.principal;
    }

    private boolean isLockedOut(String key) {
        FailureWindow w = loginFailures.get(key);
        if (w == null) {
            return false;
        }
        synchronized (w) {
            if (w.lockedUntil > System.currentTimeMillis()) {
                return true;
            }
            if (w.lockedUntil > 0L) {
                w.count = 0;
                w.lockedUntil = 0L;
            }
            return false;
        }
    }

    private void recordFailure(String key) {
        PluginSettings s = service.getSettings();
        long now = System.currentTimeMillis();
        if (loginFailures.size() >= MAX_FAILURE_ENTRIES && !loginFailures.containsKey(key)) {
            pruneFailureMap(now, s.webLockoutMs);
            if (loginFailures.size() >= MAX_FAILURE_ENTRIES) {
                evictOldestFailureEntry(now);
            }
        }
        FailureWindow w = loginFailures.computeIfAbsent(key, k -> new FailureWindow());
        synchronized (w) {
            w.lastTouchedAt = now;
            w.count++;
            if (w.count >= s.webMaxFailedAttempts) {
                w.lockedUntil = now + s.webLockoutMs;
                w.count = 0;
            }
        }
    }

    private void evictOldestFailureEntry(long now) {
        String oldestUnlockedKey = null;
        long oldestUnlockedTouch = Long.MAX_VALUE;
        String oldestAnyKey = null;
        long oldestAnyTouch = Long.MAX_VALUE;
        for (Map.Entry<String, FailureWindow> entry : loginFailures.entrySet()) {
            FailureWindow w = entry.getValue();
            long touched;
            boolean locked;
            synchronized (w) {
                touched = w.lastTouchedAt;
                locked = w.lockedUntil > now;
            }
            if (!locked && touched < oldestUnlockedTouch) {
                oldestUnlockedTouch = touched;
                oldestUnlockedKey = entry.getKey();
            }
            if (touched < oldestAnyTouch) {
                oldestAnyTouch = touched;
                oldestAnyKey = entry.getKey();
            }
        }
        String victim = oldestUnlockedKey != null ? oldestUnlockedKey : oldestAnyKey;
        if (victim != null) {
            loginFailures.remove(victim);
        }
    }

    private void clearFailure(String key) {
        loginFailures.remove(key);
    }

    private void pruneStateMapsIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastPruneAt < PRUNE_INTERVAL_MS) {
            return;
        }
        lastPruneAt = now;
        pruneSessionMap(playerSessions, now);
        pruneSessionMap(adminSessions, now);
        pruneFailureMap(now, service.getSettings().webLockoutMs);
    }

    private static void putSessionBounded(Map<String, SessionInfo> store, String token, SessionInfo info) {
        long now = System.currentTimeMillis();
        // 单账号会话数上限：避免单账号反复登录挤掉其他玩家的会话
        String principalKey = PasswordUtil.normalizeNameKey(info.principal);
        int principalCount = 0;
        String oldestPrincipalToken = null;
        long oldestPrincipalExp = Long.MAX_VALUE;
        for (Map.Entry<String, SessionInfo> entry : store.entrySet()) {
            SessionInfo cur = entry.getValue();
            if (cur == null || cur.expiresAt <= now) {
                store.remove(entry.getKey());
                continue;
            }
            if (PasswordUtil.normalizeNameKey(cur.principal).equals(principalKey)) {
                principalCount++;
                if (cur.expiresAt < oldestPrincipalExp) {
                    oldestPrincipalExp = cur.expiresAt;
                    oldestPrincipalToken = entry.getKey();
                }
            }
        }
        if (principalCount >= MAX_SESSIONS_PER_PRINCIPAL && oldestPrincipalToken != null) {
            store.remove(oldestPrincipalToken);
        }
        if (store.size() >= MAX_SESSION_ENTRIES) {
            pruneSessionMap(store, now);
            if (store.size() >= MAX_SESSION_ENTRIES) {
                String oldestKey = null;
                long minExp = Long.MAX_VALUE;
                for (Map.Entry<String, SessionInfo> entry : store.entrySet()) {
                    if (entry.getValue().expiresAt < minExp) {
                        minExp = entry.getValue().expiresAt;
                        oldestKey = entry.getKey();
                    }
                }
                if (oldestKey != null) {
                    store.remove(oldestKey);
                }
            }
        }
        store.put(token, info);
    }

    private static void pruneSessionMap(Map<String, SessionInfo> store, long now) {
        for (Map.Entry<String, SessionInfo> entry : store.entrySet()) {
            if (entry.getValue().expiresAt <= now) {
                store.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private void pruneFailureMap(long now, long lockoutMs) {
        long staleThreshold = Math.max(lockoutMs * 2L, 600_000L);
        for (Map.Entry<String, FailureWindow> entry : loginFailures.entrySet()) {
            FailureWindow w = entry.getValue();
            boolean removable;
            synchronized (w) {
                removable = w.lockedUntil <= now && (now - w.lastTouchedAt) > staleThreshold;
            }
            if (removable) {
                loginFailures.remove(entry.getKey(), w);
            }
        }
    }

    private boolean isTrustedProxyRequest(HttpExchange ex) {
        if (!service.getSettings().webTrustProxyHeaders) {
            return false;
        }
        InetSocketAddress remote = ex.getRemoteAddress();
        return remote != null && remote.getAddress() != null && remote.getAddress().isLoopbackAddress();
    }

    private static boolean hasProxyHeaders(HttpExchange ex) {
        Headers h = ex.getRequestHeaders();
        return nonEmpty(h.getFirst("X-Forwarded-For"))
                || nonEmpty(h.getFirst("X-Real-IP"))
                || nonEmpty(h.getFirst("Forwarded"));
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private boolean isSameOriginAllowed(HttpExchange ex) {
        Headers h = ex.getRequestHeaders();
        String fetchSite = h.getFirst("Sec-Fetch-Site");
        if (nonEmpty(fetchSite)) {
            String v = fetchSite.trim().toLowerCase(Locale.ROOT);
            if ("cross-site".equals(v)) {
                return false;
            }
        }
        String origin = h.getFirst("Origin");
        if (!nonEmpty(origin)) {
            return true;
        }
        String hostHeader = h.getFirst("Host");
        if (isTrustedProxyRequest(ex) && nonEmpty(h.getFirst("X-Forwarded-Host"))) {
            hostHeader = h.getFirst("X-Forwarded-Host").split(",")[0].trim();
        }
        if (!nonEmpty(hostHeader)) {
            return false;
        }
        try {
            URI originUri = URI.create(origin.trim());
            String originHost = originUri.getHost();
            if (originHost == null) {
                return false;
            }
            int originPort = originUri.getPort();
            String originAuthority = originPort > 0
                    ? (originHost + ":" + originPort)
                    : originHost;
            String normalizedHost = hostHeader.trim();
            if (originAuthority.equalsIgnoreCase(normalizedHost)) {
                return true;
            }
            // 兼容反代隐藏默认端口（如 Origin 带 443/80 或 Host 不带端口）
            String hostWithoutPort = stripDefaultPort(normalizedHost);
            return originHost.equalsIgnoreCase(hostWithoutPort)
                    && (originPort == -1 || originPort == 80 || originPort == 443);
        } catch (IllegalArgumentException ex2) {
            return false;
        }
    }

    private static String stripDefaultPort(String hostHeader) {
        int colon = hostHeader.lastIndexOf(':');
        if (colon > 0 && hostHeader.indexOf(']') < colon) {
            String portPart = hostHeader.substring(colon + 1);
            if ("80".equals(portPart) || "443".equals(portPart)) {
                return hostHeader.substring(0, colon);
            }
        }
        return hostHeader;
    }

    private String clientIp(HttpExchange ex) {
        if (isTrustedProxyRequest(ex)) {
            String realIp = ex.getRequestHeaders().getFirst("X-Real-IP");
            if (nonEmpty(realIp)) {
                return realIp.trim();
            }
            String fwd = ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (nonEmpty(fwd)) {
                String[] parts = fwd.split(",");
                for (int i = parts.length - 1; i >= 0; i--) {
                    String candidate = parts[i].trim();
                    if (!candidate.isEmpty()) {
                        return candidate;
                    }
                }
            }
        }
        InetSocketAddress remote = ex.getRemoteAddress();
        return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
    }

    private static String readCookie(HttpExchange ex, String name) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return null;
        }
        for (String header : cookies) {
            String[] parts = header.split(";");
            for (String part : parts) {
                int eq = part.indexOf('=');
                if (eq > 0 && name.equals(part.substring(0, eq).trim())) {
                    return part.substring(eq + 1).trim();
                }
            }
        }
        return null;
    }

    private void setSessionCookie(HttpExchange ex, String name, String value, int maxAgeSeconds) {
        boolean isHttps = isTrustedProxyRequest(ex)
                && "https".equalsIgnoreCase(ex.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        String cookie = name + "=" + value + "; Path=/; HttpOnly; SameSite=Lax"
                + (isHttps ? "; Secure" : "")
                + "; Max-Age=" + Math.max(0, maxAgeSeconds);
        ex.getResponseHeaders().add("Set-Cookie", cookie);
    }

    private static JSONObject readJsonBody(HttpExchange ex) throws IOException {
        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        try (InputStream in = ex.getRequestBody();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > MAX_BODY_BYTES) {
                    return null;
                }
                out.write(buf, 0, n);
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                return new JSONObject();
            }
            if (nonEmpty(contentType) && !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                return null;
            }
            return new JSONObject(text);
        } catch (JSONException ex2) {
            return null;
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> map = new HashMap<>();
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) {
                    map.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    private boolean trySendStaticAsset(HttpExchange ex, String rawPath, String adminPath) throws IOException {
        if (rawPath == null || rawPath.contains("..") || rawPath.contains("\\")) {
            return false;
        }
        String normalized = rawPath;
        String contentType = STATIC_ASSETS.get(normalized);
        if (contentType == null && adminPath != null && !adminPath.isEmpty() && normalized.startsWith(adminPath + "/")) {
            String stripped = normalized.substring(adminPath.length());
            contentType = STATIC_ASSETS.get(stripped);
            if (contentType != null) {
                normalized = stripped;
            }
        }
        if (contentType == null) {
            return false;
        }
        boolean cacheable = normalized.startsWith("/vendor/") || normalized.startsWith("/images/");
        sendStaticResource(ex, "/web" + normalized, contentType, cacheable);
        return true;
    }

    private void sendStaticResource(HttpExchange ex, String resourcePath, String contentType, boolean longCache) throws IOException {
        try (InputStream in = EmbeddedWebServer.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                sendJson(ex, 404, errorJson("静态资源未找到"));
                return;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            byte[] bytes = out.toByteArray();
            applySecurityHeaders(ex.getResponseHeaders(), contentType);
            ex.getResponseHeaders().set("Cache-Control", longCache ? "public, max-age=86400" : "no-cache");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private static void sendJson(HttpExchange ex, int status, JSONObject payload) throws IOException {
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        applySecurityHeaders(ex.getResponseHeaders(), "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void applySecurityHeaders(Headers headers, String contentType) {
        headers.set("Content-Type", contentType);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "same-origin");
        headers.set("Content-Security-Policy",
                "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'self'");
    }

    private static JSONObject errorJson(String message) {
        JSONObject obj = new JSONObject();
        obj.put("success", false);
        obj.put("message", message);
        return obj;
    }
}

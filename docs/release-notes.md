# GBCServerPlugin v0.1.1

GBCServerPlugin 是面向小型 Minecraft Java 服务器（Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`）的 **Gbcserver-Go 轻量便携版**，以单个插件 JAR 集成白名单授权、内嵌 Web 门户/后台、每日签到、积分商城、物品兑换码与排行榜功能。

GBCServerPlugin is the lightweight single-JAR portable edition of **Gbcserver-Go** for small Minecraft Java servers (Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`), bundling whitelist authorization, an embedded Web portal/admin panel, daily check-ins, a points shop, coupons, and leaderboards.

## 更新日志

### 安全加固（P0 / P1）

- [安全] **防止无密码白名单账号被抢注**：公开网页注册遇到已存在的白名单记录时一律拒绝，引导本人在游戏内执行 `/gbc passwd <密码>` 或由管理员重置。
- [安全] **反代场景防抢注管理员**：当 `web.trust-proxy-headers` 开启或请求含代理头（`X-Forwarded-For` / `X-Real-IP` / `Forwarded`）时禁止网页端 `/api/admin/setup`，统一引导通过服务端控制台执行 `/gbc admin webpass`。
- [安全] **全链路会话吊销与封禁拦截**：封禁、删除、修改密码以及控制台重置管理员后立即吊销对应 Web Session；封禁玩家不可再使用兑换码；兑换码过期时间解析异常时默认拒绝（fail-closed）。
- [安全] **Web 与反代防护增强**：仅在 loopback 反代下信任代理头并取最右侧真实 IP；为 Session 与防爆破表增加定时过期清理与容量上限；移除 `/admin.html` 绕过路径并在自定义 `admin-path` 时隐藏前台入口；补充同源 CSRF 校验、`Content-Type` 校验、HTTPS `Secure` Cookie 与 `Content-Security-Policy` 响应头。

### 并发、Folia 兼容与体验修复（P1 / P2 / P3）

- [修复] **线程安全隔离**：HTTP 线程不再直接调用 Bukkit API，改为读取线程安全会话快照与主线程缓存元数据；配置重载与 Web 热更新统一加锁串行化。
- [修复] **物品发货防重入与满包保护**：发货锁保持至数据库核销完成后再释放，消除重复发货竞态；发放前模拟校验背包空位，背包满时安全保留在待领账本并提醒玩家。
- [修复] **商城 GUI 与指令修复**：拦截 `InventoryDragEvent` 防止向商城界面拖入物品；统一 `/gbc profile`、`/gbc top`、`/gbc passwd` 的 `gbc.use` 权限校验；修复积分调整/连签奖励整型溢出及正版 UUID 同步冲突。
- [优化] **前端与工程化优化**：修复管理后台时区设为 `UTC+0` 被覆盖为 `8` 的问题；列表操作全面改用 `data-*` 事件委托并补充高危删除二次确认；`/gbc admin reload` 在监听地址与端口未变时不再中断重启 Web 服务；`plugin.yml` 版本号通过 Maven 资源过滤自动同步，新增安全与边界回归单测。

## Changelog

### Security Hardening (P0 / P1)

- [Security] **Prevent takeover of passwordless whitelist accounts**: Public web registration now rejects existing usernames, directing players to set a password in-game via `/gbc passwd <password>` or through an administrator reset.
- [Security] **Reverse-proxy admin setup guard**: Disabled browser-based `/api/admin/setup` whenever `web.trust-proxy-headers` is enabled or proxy headers (`X-Forwarded-For`, `X-Real-IP`, `Forwarded`) are present; use `/gbc admin webpass` in the server console instead.
- [Security] **Immediate session revocation & ban enforcement**: Banning, deleting, or resetting passwords/admin credentials immediately revokes active Web sessions; banned players cannot redeem coupons; invalid coupon expiration timestamps fail closed.
- [Security] **Web & proxy hardening**: Trust proxy headers only from loopback peers (reading the rightmost client IP); added bounded capacity and periodic pruning for sessions and lockout windows; removed `/admin.html` direct bypass and hid the admin link on custom `admin-path`; added same-origin CSRF checks, `Content-Type` validation, HTTPS `Secure` cookies, and `Content-Security-Policy` headers.

### Concurrency, Folia Compatibility & Quality Fixes (P1 / P2 / P3)

- [Fix] **Thread-safe Bukkit isolation**: HTTP worker threads now read thread-safe snapshots and cached main-thread server metadata instead of calling Bukkit APIs directly; serialized config reloads and Web live patches under a shared lock.
- [Fix] **Re-entrancy-safe delivery & full-inventory protection**: Held per-player delivery locks through database finalization to prevent duplicate item grants; simulated inventory capacity before granting items so full inventories safely retain pending deliveries.
- [Fix] **Shop GUI & command fixes**: Blocked `InventoryDragEvent` inside shop GUIs; enforced `gbc.use` consistently across `/gbc profile`, `/gbc top`, and `/gbc passwd`; fixed integer overflow in points/streak calculations and premium UUID sync conflicts.
- [Improvement] **Frontend & build improvements**: Fixed `UTC+0` timezone offset being overwritten to `8` in the admin UI; migrated list actions to `data-*` event delegation with destructive-action confirmations; avoided restarting the Web listener on `/gbc admin reload` when host and port are unchanged; synced `plugin.yml` version via Maven resource filtering and expanded security/boundary unit tests.

## 安装与升级 / Install & Upgrade

1. 下载 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 中的 `GBCServerPlugin-0.1.1.jar`。
2. 停服后替换服务端 `plugins/` 目录中的旧版本 JAR（无需删除 `plugins/GBCServerPlugin/` 中的已有 `config.yml` 与 `gbcserver.db`），重新启动服务器即可。
3. 首次安装的用户请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download `GBCServerPlugin-0.1.1.jar` from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), replace the previous JAR in `plugins/` while keeping your existing `plugins/GBCServerPlugin/config.yml` and `gbcserver.db`, and restart the server. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

# GBCServerPlugin v0.1.2

GBCServerPlugin 是面向小型 Minecraft Java 服务器（Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`）的 **Gbcserver-Go 轻量便携版**，以单个插件 JAR 集成白名单授权、内嵌 Web 门户/后台、每日签到、积分商城、物品兑换码与排行榜功能。

GBCServerPlugin is the lightweight single-JAR portable edition of **Gbcserver-Go** for small Minecraft Java servers (Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`), bundling whitelist authorization, an embedded Web portal/admin panel, daily check-ins, a points shop, coupons, and leaderboards.

## 更新日志

### 安全加固与可用性保护（P1 / P2）

- [安全] **移出 SQLite 全局锁内的 BCrypt 计算**：`authenticateWebPlayer`、`changePlayerPassword`、`verifyAdminLogin` 将高耗时 BCrypt 校验与哈希全部移至 `dbLock` 之外（保留短锁快照与二次状态复核/乐观锁），消除高并发登录拖垮白名单与游戏内指令的 DoS 风险。
- [安全] **内嵌 Web 超时与有界线程池**：默认配置 `sun.net.httpserver.maxReqTime=15`、`maxRspTime=30`、`nodelay=true`（不覆盖用户手动 JVM 参数），并将固定 4 线程无界队列升级为有界 `ThreadPoolExecutor`（4–16 线程、64 队列、`AbortPolicy`），抵御慢速连接耗尽。
- [安全] **双维度防爆破与单账号会话上限**：玩家与管理员登录均改为 IP + 用户名双维度限流；失败表满 4096 时淘汰最旧未锁定条目而非放弃记录；单账号最多保留 5 个并发会话，防止单账号刷登录挤掉其他玩家会话。
- [安全] **密码与授权窗口收口**：统一按 UTF-8 字节数校验密码上限 72 字节（避免中文/多字节密码被 bcrypt 截断）；玩家改密、管理员重置密码及退出登录同步撤销已签发的 `web_auth` 进服窗口；已设密码账号限制游戏内 `/gbc passwd` 重复明文改密，并在游戏内执行 `/gbc admin webpass` 时给出日志安全提示。

### 兼容性、管理端与体验增强

- [兼容] **Folia 实体注销（`retired`）锁释放修复**：`SchedulerCompat` 新增 `onRetired` / `onRejected` 回调，覆盖 Folia 实体注销、调度返回 `null` 及异常场景，彻底消除发货、商城 GUI 购买与 `/coupon` 并发锁永久泄漏。
- [兼容] **MC 1.13–1.21+ 非物品材质防护**：`ItemDeliveryService.resolveMaterial()` 补充 `mat.isItem()` 与 `LEGACY_` 过滤，并在 `ItemStack` 构造处增加异常隔离兜底，防止水/岩浆/空气等非物品方块导致商城 GUI 或发货循环崩溃。
- [功能] **新增 `/gbc claim` 指令**：玩家背包满清理空间后可直接输入 `/gbc claim` 领取暂存待发物品，无需重新进服。
- [功能] **管理后台与 API 完善**：`GET /api/shop/items` 在商城关闭时返回 `403`，新增管理员专用 `GET /api/admin/shop`；`GET /api/admin/users` 与 `GET /api/admin/coupons` 支持 `limit`/`offset` 分页与 `total` 返回；管理端页面补齐“重置密码”按钮、多物品礼包兑换码与“一次性 / 每人限领一次”开关，并同步更新 `openapi.yaml` 与文档（单测扩展至 14/14 全绿）。

## Changelog

### Security & Availability Hardening (P1 / P2)

- [Security] **BCrypt moved outside SQLite global lock**: `authenticateWebPlayer`, `changePlayerPassword`, and `verifyAdminLogin` now run BCrypt hashing/verification outside `dbLock` (with re-verification/optimistic locking on commit), preventing concurrent login attempts from stalling pre-login whitelist checks and in-game commands.
- [Security] **Embedded HTTP timeouts & bounded worker pool**: Configured default `sun.net.httpserver.maxReqTime=15`, `maxRspTime=30`, and `nodelay=true` (respecting user JVM flags) and replaced the fixed 4-thread unbounded pool with a bounded `ThreadPoolExecutor` (4–16 threads, 64 queue capacity, `AbortPolicy`).
- [Security] **Dual-dimension brute-force lockout & per-account session cap**: Enforced both IP and username lockout tracking for player/admin logins; evicted oldest unlocked entries instead of dropping new failures when the lockout table reaches 4096; capped concurrent sessions at 5 per principal.
- [Security] **Password & `web_auth` revocation hardening**: Enforced the 72-byte UTF-8 bcrypt limit across all password flows; revoked active `web_auth` join windows on password change, admin reset, and logout; restricted in-game `/gbc passwd` to initial password setup when Web is enabled and added a log-exposure warning for in-game `/gbc admin webpass`.

### Compatibility, Admin UI & UX Improvements

- [Compatibility] **Folia entity retirement lock cleanup**: Added `onRetired` and `onRejected` callbacks to `SchedulerCompat`, preventing permanent per-player lock leaks in item delivery, shop GUI purchases, and `/coupon` when players disconnect or retire on Folia.
- [Compatibility] **MC 1.13–1.21+ non-item material guard**: Added `mat.isItem()` and `LEGACY_` filtering to `ItemDeliveryService.resolveMaterial()` plus defensive `IllegalArgumentException` handling during `ItemStack` creation.
- [Feature] **Added `/gbc claim` command**: Players can manually trigger pending deliveries after clearing inventory space without reconnecting.
- [Feature] **Admin panel & API parity**: Public `GET /api/shop/items` now returns `403` when the shop is disabled while admins use the new `GET /api/admin/shop`; added `limit`/`offset`/`total` pagination to `GET /api/admin/users` and `GET /api/admin/coupons`; added password reset, multi-item bundle coupons, and reusable (`oneTimeUse`) toggle to the admin UI, with updated `openapi.yaml` and 14/14 passing tests.

## 安装与升级 / Install & Upgrade

1. 下载 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 中的 `GBCServerPlugin-0.1.2.jar`。
2. 停服后替换服务端 `plugins/` 目录中的旧版本 JAR（无需删除 `plugins/GBCServerPlugin/` 中的已有 `config.yml` 与 `gbcserver.db`），重新启动服务器即可。
3. 首次安装的用户请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download `GBCServerPlugin-0.1.2.jar` from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), replace the previous JAR in `plugins/` while keeping your existing `plugins/GBCServerPlugin/config.yml` and `gbcserver.db`, and restart the server. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

# GBCServerPlugin v0.1.3

GBCServerPlugin 是面向小型 Minecraft Java 服务器（Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`）的 **Gbcserver-Go 轻量便携版**，以单个插件 JAR 集成白名单授权、内嵌 Web 门户/后台、每日签到、积分商城、物品兑换码与排行榜功能。

GBCServerPlugin is the lightweight single-JAR portable edition of **Gbcserver-Go** for small Minecraft Java servers (Bukkit / Spigot / Paper / Purpur / Leaves / Folia `1.13+`), bundling whitelist authorization, an embedded Web portal/admin panel, daily check-ins, a points shop, coupons, and leaderboards.

## 更新日志

### 功能与交互体验优化

- [功能] **新增管理端网页自助改密**：新增 `POST /api/admin/password` 接口与管理后台「功能与配置」中的修改管理员密码表单（校验 8–72 字节 UTF-8 长度、在 `dbLock` 外执行 BCrypt 校验与哈希并采用乐观锁提交），修改成功后自动吊销全部旧管理会话并签发新 Cookie。
- [体验] **管理后台列表分页**：玩家列表与兑换码列表接入基于 `limit`/`offset`/`total` 的分页控件（每页 50 条，删除末页记录时自动回退页码）。
- [体验] **玩家门户近期签到记录展示**：签到卡片新增近期签到日期标签（调用 `GET /api/player/sign-history`，最多展示最近 7 次签到日期）。
- [修复] **只读查询不再隐式建档**：`/gbc profile` 与 `/gbc shop` 改为只读查询 `getUserByName()`，避免白名单关闭且 `auto-create-user-on-join: false` 时静默创建 `active` 玩家记录；同步补全 `/gbc help` 中的 `/gbc claim` 说明、修正网页与游戏内 `/gbc passwd` 文案，并在 `/gbc admin reload` 提示中注明需重启生效的配置项。

### 兼容性加固

- [兼容] **支持 Geyser / Floodgate 基岩版用户名**：新增 `whitelist.floodgate-prefix` 配置项（默认空串保持向后兼容，支持 Web 管理端热更新），启用后同时允许标准 Java 用户名与带指定前缀的基岩版用户名（含内部空格，3–32 位）完成注册、白名单管理与签到。
- [兼容] **精简 JRE 与 Folia 运行时加固**：捕获内嵌 Web 创建与启动阶段的 `LinkageError`，在缺少 `jdk.httpserver` 模块的裁剪 JRE 上自动降级禁用 Web 并保留游戏内功能；`/gbc admin reload` 改为异步调度执行，避免阻塞 Folia 区域线程或主线程；`whitelist.mode: off` 时在 `AsyncPlayerPreLoginEvent` 中直接放行；`listServerItemIds()` 优先使用 `Material.getKey()`。
- [兼容] **子路径反向代理与旧版浏览器适配**：玩家端与管理端静态资源及 API 请求全面改为相对路径，`EmbeddedWebServer` 支持 `*/app.css` 匹配，可直接部署在 `/gbc/` 等子路径反代后；移除管理端前端中的 ES2020 `??` 语法，同步更新 `openapi.yaml` 与文档（单测扩展至 17/17 全绿）。

## Changelog

### Functional & UX Improvements

- [Feature] **Web-based admin password change**: Added `POST /api/admin/password` and an in-panel password change form under Admin → Features & Config (enforces 8–72 UTF-8 bytes, runs BCrypt outside `dbLock` with optimistic locking, revokes all prior admin sessions, and issues a fresh session cookie).
- [UX] **Admin list pagination**: Added 50-per-page pagination controls (`limit`/`offset`/`total`) with automatic empty-page clamping for both users and coupons tables.
- [UX] **Recent check-in history in player portal**: Displays up to 7 recent check-in dates via `GET /api/player/sign-history` inside the check-in card.
- [Fix] **Read-only profile & shop lookups**: Switched `/gbc profile` and `/gbc shop` to read-only `getUserByName()`, preventing unintended `active` user creation when `auto-create-user-on-join` is disabled; added `/gbc claim` to `/gbc help`, clarified `/gbc passwd` hints, and noted restart-only config keys in `/gbc admin reload`.

### Compatibility Hardening

- [Compatibility] **Geyser / Floodgate Bedrock username support**: Added `whitelist.floodgate-prefix` (empty by default, live-editable in `/admin` and documented in `openapi.yaml`) so Bedrock players with a configured prefix (3–32 chars, internal spaces allowed) can register, join whitelists, and check in alongside standard Java usernames.
- [Compatibility] **Trimmed JRE & Folia hardening**: Gracefully degrades embedded Web when `jdk.httpserver` is absent (`LinkageError` caught on both construction and startup); runs `/gbc admin reload` asynchronously to avoid blocking Folia/main threads; short-circuits `AsyncPlayerPreLoginEvent` when `whitelist.mode` is `off`; uses `Material.getKey()` with fallback in `listServerItemIds()`.
- [Compatibility] **Subpath reverse proxy & legacy browser support**: Switched player and admin UI assets/API calls to relative paths with `*/app.css` routing for subpath proxies (e.g. `/gbc/`), removed ES2020 `??` operators from `admin.html`, and synced `openapi.yaml` and docs (17/17 passing tests).

## 安装与升级 / Install & Upgrade

1. 下载 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 中的 `GBCServerPlugin-0.1.3.jar`。
2. 停服后替换服务端 `plugins/` 目录中的旧版本 JAR（无需删除 `plugins/GBCServerPlugin/` 中的已有 `config.yml` 与 `gbcserver.db`），重新启动服务器即可。
3. 首次安装的用户请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download `GBCServerPlugin-0.1.3.jar` from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), replace the previous JAR in `plugins/` while keeping your existing `plugins/GBCServerPlugin/config.yml` and `gbcserver.db`, and restart the server. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

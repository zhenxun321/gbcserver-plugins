# GBCServerPlugin 部署与配置指南 / Deployment & Configuration Guide

本文档说明 `GBCServerPlugin`（Gbcserver-Go 轻量便携版）的安装部署、目录结构、`config.yml` 全量配置项、反向代理与 HTTPS 接入、数据备份迁移以及常见问题排查。

English: This guide covers installation, data directory layout, full `config.yml` reference, reverse proxy and HTTPS setup, backup/migration, and troubleshooting for `GBCServerPlugin` (the lightweight single-JAR edition of Gbcserver-Go).

## 运行环境要求 / Requirements

- **Minecraft 服务端与发行版**：
  - 现代 Bukkit 系（Bukkit / Spigot / Paper / Purpur / Leaves / **Folia**，`1.13` – `26.4.1`）：使用 `GBCServerPlugin-<ver>-bukkit-1.13-26.4.1.jar`（Java 8 – 21+）
  - 低版本 Bukkit 系（Bukkit / Spigot / Paper，`1.8.8` – `1.12.2`）：使用 `GBCServerPlugin-<ver>-bukkit-legacy-1.8.8-1.12.2.jar`（Java 8 – 21）
  - SpongeAPI 7（`1.12.2`）：使用 `GBCServerPlugin-<ver>-sponge-api7-1.12.2.jar`（Java 8）
  - SpongeAPI 8（`1.16.5`）：使用 `GBCServerPlugin-<ver>-sponge-api8-1.16.5.jar`（Java 8 – 17）
  - SpongeAPI 14（`1.21.4`）：使用 `GBCServerPlugin-<ver>-sponge-api14-1.21.4.jar`（Java 21+）
- **数据存储与可选 SQLite 驱动**：全部 9 个发行版均默认采用**零依赖多文件原子 JSON 存储**（`data/` 目录），单包体积均约 400 KB，无需外部数据库或驱动；若需切换至 SQLite，Bukkit / Legacy 可直接复用服务端内置 `sqlite-jdbc`，Sponge / Fabric / Forge / NeoForge 可将 `sqlite-jdbc-*.jar` 放入数据目录 `libs/` 或开启 `database.sqlite.auto-download: true`（默认地址自动校验 SHA-256）
- **网络端口**：默认监听本机 `127.0.0.1:8080`（可在 `config.yml` 中修改）

English: Choose the matching edition JAR for Bukkit/Spigot/Paper/Purpur/Leaves/Folia (`1.13`–`26.4.1` or legacy `1.8.8`–`1.12.2`), Sponge (API 7/8/14), or Fabric/Forge/NeoForge (`1.20.1`/`1.21.1`). All 9 editions default to zero-dependency multi-file atomic JSON storage (~400 KB per JAR). SQLite is optional (`database.type: "sqlite"`): Bukkit editions reuse the server-bundled driver, while Sponge/Mod editions load `libs/sqlite-jdbc-*.jar` or opt-in auto-download with SHA-256 verification. The embedded Web server listens on `127.0.0.1:8080` by default.

## 安装与首次初始化 / Installation & Initial Setup

1. 从 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 下载 `GBCServerPlugin-<version>.jar`（或自行执行 `mvn clean test package` 从 `target/` 获取）。
2. 将 JAR 文件放入 Minecraft 服务端的 `plugins/` 目录，启动或重启服务器。
3. 首次启动会自动生成 `config.yml` 与默认 JSON 数据目录 `data/`（若升级自 v0.2.0 且目录下已存在非空 `gbcserver.db`、同时 `config.yml` 未显式设置 `database.type`，插件会自动沿用 SQLite 模式以保护旧数据）。
4. 在**服务端控制台**创建 Web 管理员账号（密码长度 8–72 字符）：

```text
/gbc admin webpass admin 你的强密码
```

> **安全边界**：网页端首次初始化接口（`POST /api/admin/setup`）仅接受本机回环连接（`127.0.0.1` / `::1`），且一旦开启 `web.trust-proxy-headers: true` 或请求中存在 `X-Forwarded-For` / `X-Real-IP` / `Forwarded` 代理头即自动拒绝，以防公网反代场景被抢注。远程服务器请始终通过控制台指令 `/gbc admin webpass` 完成初始化或密码重置。

English: Drop `GBCServerPlugin-<version>.jar` into `plugins/` and start the server. Run `/gbc admin webpass <username> <password>` (8–72 chars) in the server console to create or reset the Web admin account. Browser-based initial setup (`POST /api/admin/setup`) is strictly limited to direct loopback connections without proxy headers and is disabled whenever `web.trust-proxy-headers` is enabled.

## 目录与数据文件 / Data Directory Layout

首次启动后，插件会在数据目录（Bukkit 系为 `plugins/GBCServerPlugin/`，Sponge / Fabric / Forge / NeoForge 版为 `config/gbcserverplugin/`）下维护以下文件：

| 路径 | 用途 |
| --- | --- |
| `config.yml` | 插件配置文件（版本升级启动时会自动补齐新增配置项并备份旧配置至 `config.yml.bak`；在 `/admin` 修改功能与配置会自动写回并热生效） |
| `data/` | 默认零依赖多文件原子 JSON 数据目录，包含 `users.json`、`shop_items.json`、`coupons.json`、`pending_deliveries.json`、`admin.json`（及对应的 `.bak` 自动恢复备份） |
| `libs/` | 可选 SQLite 模式下外置 `sqlite-jdbc-*.jar` 驱动扫描与自动下载目录 |
| `gbcserver.db`（可选） | SQLite 模式主数据库（自动启用 `WAL` 模式、`foreign_keys = ON` 与单锁串行化事务）；运行时同时存在 `gbcserver.db-wal` / `gbcserver.db-shm` |

**请勿在服运行时直接手工修改 `data/*.json` 或 SQLite 文件**；所有用户、积分、商品、兑换码与白名单操作均应通过游戏内指令或 Web 管理后台完成。

English: Runtime files reside in `plugins/GBCServerPlugin/` (Bukkit) or `config/gbcserverplugin/` (Sponge / Fabric / Forge / NeoForge): `config.yml` (upgraded versions automatically sync newly added options while backing up `config.yml.bak`), the default atomic JSON storage directory `data/` (`users.json`, `shop_items.json`, `coupons.json`, `pending_deliveries.json`, `admin.json`), optional external driver directory `libs/`, and optional SQLite WAL database `gbcserver.db`. Do not edit storage files manually while the server is running; use in-game commands or `/admin` instead.

## `config.yml` 全量配置参考 / Configuration Reference

| 配置项 | 类型 | 默认值 | 允许范围 / 说明 | Web 热改 |
| --- | --- | --- | --- | :---: |
| `server-name` | string | `"GBC Minecraft Server"` | 展示在游戏内提示与 Web 页面标题 | 是 |
| `database.type` | string | `"json"` | 存储后端：`json`（默认，零依赖多文件原子 JSON）或 `sqlite`（可选外置驱动，修改需重启） | 否 |
| `database.json-dir` | string | `"data"` | JSON 模式数据目录名（相对于插件数据目录，修改需重启） | 否 |
| `database.filename` | string | `"gbcserver.db"` | SQLite 模式数据库文件名（相对于插件数据目录，修改需重启） | 否 |
| `database.sqlite.driver-dir` | string | `"libs"` | 外置 `sqlite-jdbc-*.jar` 扫描与下载目录（修改需重启） | 否 |
| `database.sqlite.auto-download` | bool | `false` | SQLite 模式下未找到本地驱动时是否自动从 Maven Central 下载官方 `sqlite-jdbc` 并校验 SHA-256 | 否 |
| `database.sqlite.driver-url` | string | `""` | 自定义 `sqlite-jdbc` 下载镜像地址（留空使用 Maven Central 官方地址） | 否 |
| `whitelist.mode` | string | `"web_auth"` | `web_auth`（网页授权进服）/ `static`（静态白名单）/ `off`（关闭） | 是 |
| `whitelist.web-auth-window-minutes` | int | `30` | `1–1440`，`web_auth` 模式下网页登录后可进服有效时长（分钟） | 是 |
| `whitelist.auto-create-user-on-join` | bool | `false` | `whitelist.mode: off` 时新玩家首次进服是否自动建档 | 是 |
| `whitelist.floodgate-prefix` | string | `""` | Geyser / Floodgate 基岩版玩家前缀（留空仅允许标准 Java 用户名；如 `.` 或 `*`，最长 8 字符） | 是 |
| `signin.enabled` | bool | `false` | 每日签到模块开关 | 是 |
| `signin.timezone-offset-hours` | int | `8` | `-12` 至 `14`，签到日界线时区偏移（东八区为 `8`，UTC 为 `0`） | 是 |
| `signin.base-points` | int | `10` | `>= 0`，每日基础签到积分 | 是 |
| `signin.streak-bonus-per-day` | int | `2` | `>= 0`，连续签到每日递增额外奖励（`0` 为不叠加） | 是 |
| `signin.max-streak-bonus` | int | `20` | `>= 0`，连续签到额外奖励上限 | 是 |
| `shop.enabled` | bool | `false` | 积分商城（网页 + 游戏内箱子 GUI）开关 | 是 |
| `shop.max-item-amount` | int | `2304` | `1–100000`，单次发货允许的最大物品数量 | 是 |
| `coupon.enabled` | bool | `false` | 物品兑换码模块开关 | 是 |
| `leaderboard.enabled` | bool | `false` | 积分 / 在线时长排行榜开关 | 是 |
| `playtime.flush-interval-seconds` | int | `60` | `15–600`，在线时长定时刷盘间隔（秒，修改需重启） | 否 |
| `web.enabled` | bool | `true` | 是否启用内嵌 HTTP 服务 | 否 |
| `web.bind-host` | string | `"127.0.0.1"` | 监听地址；反代填 `127.0.0.1`，直连公网/内网填 `0.0.0.0` | 否 |
| `web.port` | int | `8080` | `1–65535`，内嵌 HTTP 监听端口 | 否 |
| `web.admin-path` | string | `"/admin"` | 管理后台路径（不可为 `/` 或 `/api*`；自定义路径后前台自动隐藏管理入口链接） | 否 |
| `web.allow-registration` | bool | `true` | 是否允许玩家在网页端自助注册账号 | 是 |
| `web.player-session-hours` | int | `168` | `1–2160`（最多 90 天），玩家 Web 会话有效期（小时） | 否 |
| `web.admin-session-hours` | int | `12` | `1–720`（最多 30 天），管理员 Web 会话有效期（小时） | 否 |
| `web.trust-proxy-headers` | bool | `false` | 仅当 `bind-host` 为本机且前置可信反代时开启；开启后读取 `X-Real-IP`/`X-Forwarded-For` 与 `X-Forwarded-Proto` | 否 |
| `web.security.max-failed-attempts` | int | `8` | `3–100`，单个 IP 连续登录/注册失败触发锁定的阈值 | 否 |
| `web.security.lockout-minutes` | int | `10` | `1–1440`，触发防爆破锁定后的冷却时长（分钟） | 否 |

> 修改支持热重载的配置后，可直接执行 `/gbc admin reload` 生效。当 `web.bind-host` 与 `web.port` 未改变时，重载不会重启或中断当前运行中的内嵌 Web 服务；若修改了 `database.*` 或 `playtime.flush-interval-seconds`，请重启服务器。

English: Settings marked as live-editable can be updated directly from `/admin` and persisted to `config.yml` without restarting. Running `/gbc admin reload` reloads `config.yml` without interrupting the Web server unless `web.bind-host`, `web.port`, or `web.enabled` changed. Changing `database.*` or `playtime.flush-interval-seconds` requires a server restart.

## 反向代理与 HTTPS 配置 / Reverse Proxy & HTTPS

内嵌 Web 服务使用 JDK 内置 HTTP 引擎，不直接终止 TLS。公网开放时**强烈建议**保持 `web.bind-host: "127.0.0.1"`，在 `config.yml` 中开启 `web.trust-proxy-headers: true`，并在前置 Nginx 或 Caddy 上启用 HTTPS：

- 当插件收到来自本机回环地址且携带 `X-Forwarded-Proto: https` 的反代请求时，会自动为会话 Cookie 添加 `Secure` 标记。
- 同源 CSRF 校验会自动兼容反代传递的 `X-Forwarded-Host` 以及默认端口 `80`/`443`。
- 客户端真实 IP 仅在回环来源且 `trust-proxy-headers: true` 时读取 `X-Real-IP` 或 `X-Forwarded-For` 最右侧可信地址，防止客户端伪造头部绕过防爆破锁定。

### Nginx 示例

```nginx
server {
    listen 443 ssl http2;
    server_name mc.example.com;

    ssl_certificate     /etc/nginx/certs/fullchain.pem;
    ssl_certificate_key /etc/nginx/certs/privkey.pem;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-Host $host;
    }
}
```

### Caddy 示例

```caddy
mc.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

English: Keep `web.bind-host: "127.0.0.1"` and set `web.trust-proxy-headers: true` behind Nginx or Caddy with HTTPS. The plugin automatically sets the `Secure` cookie flag when `X-Forwarded-Proto: https` is received from a loopback proxy, and extracts the client IP safely from `X-Real-IP` or the rightmost `X-Forwarded-For` entry.

## 权限节点与指令体系 / Permissions & Commands

| 权限节点 | 默认持有者 | 说明 |
| --- | --- | --- |
| `gbc.use` | 所有玩家（`true`） | 允许使用 `/gbc sign`、`/gbc shop`、`/gbc claim`、`/gbc profile`、`/gbc top`、`/gbc passwd` |
| `gbc.coupon` | 所有玩家（`true`） | 允许使用 `/coupon <兑换码>` |
| `gbc.admin` | OP / 控制台（`op`） | 允许使用所有 `/gbc admin ...` 管理指令 |

## 备份、迁移与安全建议 / Backup, Migration & Security

- **冷备与迁移**：先停服（确保 JSON 缓存刷盘或 SQLite WAL 日志合并回 `gbcserver.db`），完整复制数据目录（含 `config.yml`、`data/` 或 `gbcserver.db`）至备份位置或新服务器，再启动服务端。如需在 JSON 与 SQLite 之间互迁，可在运行中执行 `/gbc admin db migrate <json|sqlite>`，完成后修改 `config.yml` 的 `database.type` 并重启。
- **文件权限**：`data/users.json`、`data/admin.json` 或 `gbcserver.db` 包含玩家与管理员的 bcrypt 密码哈希及业务数据，请将插件数据目录权限限制为仅 Minecraft 运行用户可读（Linux 可执行 `chmod 700` 与 `chmod 600`）。
- **隐藏管理入口**：公网部署建议将 `web.admin-path` 修改为不易猜测的自定义路径（如 `/console-8x2k`），修改后玩家首页会自动隐藏默认的管理后台入口链接。
- **防无密码白名单抢注**：管理员通过 `/gbc admin whitelist add <玩家>` 预先添加的无密码白名单账号，不允许在公开网页注册页被直接抢注；玩家须先由管理员重置密码或在进服后使用 `/gbc passwd <密码>` 自行设定密码。

English: Stop the server before backing up or migrating `plugins/GBCServerPlugin/` so SQLite WAL journals flush cleanly. Restrict filesystem permissions on `gbcserver.db`, customize `web.admin-path` on public deployments (which automatically hides the admin link on the player page), and use `/gbc passwd` or admin reset for passwordless pre-whitelisted accounts.

## 常见问题排查 / Troubleshooting

- **网页端无法访问**：检查控制台启动日志中是否输出 `GBC 内嵌 Web 服务已启动`，确认 `web.enabled: true` 且端口未被占用；远程直连时核查 `web.bind-host: "0.0.0.0"` 与服务器防火墙/安全组规则。
- **忘记管理员密码**：在服务端控制台执行 `/gbc admin webpass <用户名> <新密码>` 立即重置，同时自动吊销所有旧的管理员会话。
- **玩家网页购买或兑换后未收到物品**：玩家离线时物品会写入 `pending_deliveries` 表，下次进服自动发放；若玩家在线但背包已满，插件会在发送前检测可用空位并安全保留待领记录，清理背包后执行 `/gbc claim` 或重新登录即可领取。
- **反代后网页提交报 403 跨站请求被拒**：确认反代正确转发了 `Host` / `X-Forwarded-Host`，并在 `config.yml` 中将 `web.trust-proxy-headers` 设为 `true`。
- **Folia 服务端兼容**：插件已声明 `folia-supported: true`，通过 `SchedulerCompat` 自动调度至 Folia 的 `GlobalRegionScheduler`、`AsyncScheduler` 与 `EntityScheduler`。

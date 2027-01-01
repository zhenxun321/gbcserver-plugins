# GBCServerPlugin API 接口对接说明 / API Integration Guide

本文档描述 `GBCServerPlugin` 内嵌 Web 服务（`EmbeddedWebServer`）提供的全部 HTTP 接口、认证 Cookie、CSRF 与安全响应头约束，以及请求与响应格式。完整的机器可读接口定义见仓库根目录的 [`openapi.yaml`](../openapi.yaml)。

English: This document describes all HTTP endpoints exposed by `GBCServerPlugin`'s embedded Web server (`EmbeddedWebServer`), including cookie-based sessions, CSRF/security headers, request/response schemas, and error semantics. See [`openapi.yaml`](../openapi.yaml) for the complete OpenAPI 3.0 specification.

## 基础约定与安全机制 / General Rules & Security

- **默认监听地址**：`http://127.0.0.1:8080`（通过 `config.yml` 的 `web.bind-host` 与 `web.port` 配置）。下文 `{base}` 表示实际访问基地址。
- **静态页面路由**：
  - `GET /`、`GET /index.html`、`GET /login.html`：玩家 Web 门户页面（完全隐藏管理端入口）
  - `GET <web.admin-path>` 与 `GET <web.admin-path>/`（默认 `/admin`）：管理员控制台页面
  - 静态资源白名单：`theme.css`、`material.css`、`shell-layout.css`、`system-redesign.css`、`visual-polish.css`、`interaction-effects.css`、`admin.css`、`theme.js`、`interaction-effects.js`、`i18n.js`、`i18n-player.js`、`i18n-admin.js`、`player.js`、`admin.js`、`/images/*` 与 `/vendor/fontawesome/*`（支持子路径反代与管理端路径下访问）
- **数据格式**：全部 API 请求体与响应体均为 UTF-8 JSON（`Content-Type: application/json`），单次请求体大小上限为 **64 KiB**。所有 API 响应均附带 `Cache-Control: no-store`。
- **会话认证（独立 Cookie 隔离）**：
  - 玩家会话使用 `gbc_player_session`（`HttpOnly; SameSite=Lax`，在可信 HTTPS 反代下自动附加 `Secure`）。
  - 管理员会话使用 `gbc_admin_session`（`HttpOnly; SameSite=Lax`，在可信 HTTPS 反代下自动附加 `Secure`）。
  - 会话保存在插件内存中（上限各 4096 条，每分钟自动清理过期项），服务器重启后需重新登录。修改密码、封禁/删除用户或控制台执行 `/gbc admin webpass` 会立即吊销对应会话。
- **同源 CSRF 防护**：所有 `POST` 接口都会校验 `Sec-Fetch-Site`（拒绝 `cross-site`）与 `Origin`（需匹配 `Host` 或可信反代的 `X-Forwarded-Host`）。非浏览器脚本调用时不发送跨站 `Origin` 即可通过。
- **防爆破锁定**：登录（玩家/管理员）与网页自助注册按客户端 IP 独立计数，默认连续失败 `8` 次锁定 `10` 分钟，期间返回 HTTP `429`。
- **安全响应头**：所有响应统一附加 `X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: same-origin` 与 `Content-Security-Policy`。

English: All APIs exchange UTF-8 JSON (64 KiB body limit, `Cache-Control: no-store`). Player and administrator sessions are strictly isolated via `HttpOnly; SameSite=Lax` cookies (`gbc_player_session` and `gbc_admin_session`, with `Secure` automatically added behind an HTTPS loopback proxy). All `POST` endpoints enforce same-origin CSRF checks (`Sec-Fetch-Site` / `Origin`) and per-IP brute-force lockouts (HTTP `429`).

## 公共接口 / Public Endpoints

| 方法与路径 | 认证 | 说明 |
| --- | --- | --- |
| `GET /api/status` | 无 | 返回服务器实时快照：名称、版本、MOTD、在线人数/上限、在线玩家列表、当前白名单模式与各模块开关状态。 |
| `GET /api/public-config` | 无 | 返回前端公开配置：服务器名称、功能模块开关、允许注册状态与系统公告（`announcement: { enabled, level, title, content }`）。 |
| `GET /api/leaderboard?sort=points\|time` | 无 | 查询 Top 20 积分（`points`，默认）或在线时长（`time`）榜单；未开启排行榜模块时返回 `403`。 |
| `GET /api/shop/items` | 无 | 返回商品列表与商城开关状态 `enabled`；未开启积分商城模块时返回 `403`。 |

## 玩家认证与功能接口 / Player Endpoints

| 方法与路径 | 认证 | 请求体 / 说明 |
| --- | --- | --- |
| `POST /api/auth/register` | 无 | 玩家自助注册。JSON `{ "username": "Steve", "password": "..." }`（密码 6–72 位）。关闭 `allow-registration` 时返回 `403`；若用户名已存在（含无密码预置白名单）则拒绝返回 `400`。当 `web.require-activation` 为 `true`（默认）时新建账号状态为 `inactive` 需管理员激活，返回 `requireActivation: true`。 |
| `POST /api/auth/login` | 无 | 玩家登录。JSON `{ "username": "Steve", "password": "..." }`。成功后签发 `gbc_player_session` Cookie；在 `web_auth` 模式下同时刷新进服授权窗口（`authorizedUntil`）。封禁或未启用账号返回 `403`，密码错误返回 `401`。 |
| `POST /api/auth/logout` | 玩家 Cookie | 注销当前玩家会话、清除 `gbc_player_session`，并同步撤销已签发的 `web_auth` 进服授权窗口。 |
| `POST /api/auth/password` | 玩家 Cookie | 修改本人密码。JSON `{ "oldPassword": "...", "newPassword": "..." }`（6–72 字节 UTF-8）。成功后吊销该玩家所有旧会话与旧 `web_auth` 窗口，并为当前请求签发新 Cookie。 |
| `GET /api/player/me` | 玩家 Cookie | 获取当前登录玩家的完整资料（积分、累计/连签天数、在线时长、白名单状态、授权截止时间戳等）。若账号已被封禁或删除则返回 `401` 并清除 Cookie。 |
| `POST /api/player/refresh-auth` | 玩家 Cookie | 在不重新输入密码的情况下刷新 `web_auth` 进服白名单授权窗口，返回最新 `authorizedUntil` 与 `user`。 |
| `POST /api/player/sign` | 玩家 Cookie | 执行每日签到（空请求体）。成功返回本次获得积分与累计数据；未开启签到或今日已签返回 `400`。 |
| `GET /api/player/sign-history` | 玩家 Cookie | 返回最近 31 条签到日期列表（`dates: ["YYYY-MM-DD", ...]`）。 |
| `POST /api/shop/purchase` | 玩家 Cookie | 兑换积分商城商品。JSON `{ "itemId": "<商品记录ID>" }`。事务扣减积分与库存并写入待发账本；玩家在线时立即触发游戏内发货，离线则下次进服自动发放。 |
| `POST /api/coupon/redeem` | 玩家 Cookie | 兑换物品兑换码。JSON `{ "code": "ABCD-EFGH" }`。校验开启状态、有效期（解析失败按 fail-closed 拒绝）、指定玩家与一次性限制后写入待发账本并尝试即时发货。 |

### 玩家登录与签到示例 / Player Login & Check-in Example

```sh
# 1. 登录并保存玩家 Cookie
curl -sS -c player.cookies -X POST 'http://127.0.0.1:8080/api/auth/login' \
  -H 'Content-Type: application/json' \
  --data '{"username":"Steve","password":"PlayerPassword123"}'

# 2. 查询个人资料
curl -sS -b player.cookies 'http://127.0.0.1:8080/api/player/me'

# 3. 执行每日签到
curl -sS -b player.cookies -X POST 'http://127.0.0.1:8080/api/player/sign'
```

## 管理员接口 / Administrator Endpoints

| 方法与路径 | 认证 | 请求体 / 说明 |
| --- | --- | --- |
| `GET /api/admin/status` | 无 | 查询是否已初始化管理员（`configured`）、当前是否已登录（`authenticated`）、登录用户名与 `serverName`。 |
| `POST /api/admin/setup` | 本机未初始化直连 | 首次初始化管理员账号。JSON `{ "username": "admin", "password": "..." }`（密码 8–72 位）。仅允许无代理头的本机回环请求，且 `trust-proxy-headers` 为 `true` 时直接返回 `403`。 |
| `POST /api/admin/login` | 无 | 管理员登录。JSON `{ "username": "admin", "password": "..." }`。成功后签发 `gbc_admin_session` Cookie。 |
| `POST /api/admin/logout` | 管理员 Cookie | 注销当前管理员会话并清除 `gbc_admin_session`。 |
| `POST /api/admin/password` | 管理员 Cookie | 修改当前登录管理员密码。JSON `{ "oldPassword": "...", "newPassword": "..." }`（8–72 字节 UTF-8）。成功后吊销全部旧管理会话并签发新 Cookie。 |
| `GET /api/admin/config` | 管理员 Cookie | 获取可通过 Web 热更新的 20 项配置快照（含 `requireActivation` 与系统公告配置，见下表）。 |
| `POST /api/admin/config` | 管理员 Cookie | 提交部分或全量可编辑配置 JSON 补丁，自动规范化并写入 `config.yml` 立即生效。 |
| `GET /api/admin/overview` | 管理员 Cookie | 获取管理端概览统计（`totalUsers`、`activeUsers`、`inactiveUsers`、`bannedUsers`、`onlinePlayers`、`maxPlayers`、`storageBackend`、`serverName`、`whitelistMode` 等）。 |
| `GET /api/admin/users?limit=100&offset=0&q=&status=` | 管理员 Cookie | 分页获取玩家账号列表（支持按 `q` 搜索用户名/UUID 及按 `status` 筛选 `active`/`inactive`/`banned`，`limit` 默认 `100`、最大 `500`）。 |
| `POST /api/admin/users/action` | 管理员 Cookie | 玩家管理动作。JSON `{ "action": "create\|activate\|unban\|ban\|delete\|points\|password", "username": "..." }`，按需附带 `password`、`amount`、`absolute`。`ban`/`delete`/`password` 会立即吊销目标玩家的所有 Web 会话（`password` 同时撤销 `web_auth` 进服窗口）。 |
| `GET /api/admin/shop` | 管理员 Cookie | 获取全部商品列表与商城开关状态 `enabled`（即使积分商城模块关闭仍可管理）。 |
| `POST /api/admin/shop` | 管理员 Cookie | 上架商品。JSON `{ "name": "...", "itemId": "minecraft:diamond", "amount": 1, "points": 10, "stock": null, "description": "" }`（`stock` 为 `null` 或留空表示无限库存）。 |
| `POST /api/admin/shop/update` | 管理员 Cookie | 编辑已有商品。JSON `{ "id": "<商品记录ID>", "name": "...", "itemId": "minecraft:diamond", "amount": 1, "points": 10, "stock": null, "description": "" }`。 |
| `POST /api/admin/shop/delete` | 管理员 Cookie | 下架商品。JSON `{ "id": "<商品记录ID>" }`。 |
| `GET /api/admin/coupons?limit=100&offset=0` | 管理员 Cookie | 分页获取兑换码及包含的奖励物品列表（`limit` 默认 `100`、最大 `300`，返回 `coupons`、`total`、`limit`、`offset`）。 |
| `POST /api/admin/coupons` | 管理员 Cookie | 创建单品或礼包兑换码。支持 `items: [{"itemId":"...","amount":1}]` 数组或单品 `itemId`+`amount`，可选 `code`（留空自动生成）、`designatedPlayer`、`validDays`（默认 `30`）、`oneTimeUse`（默认 `true`）。 |
| `POST /api/admin/coupons/delete` | 管理员 Cookie | 删除兑换码。JSON `{ "code": "..." }`。 |
| `GET /api/admin/materials` | 管理员 Cookie | 获取当前 Minecraft 服务端可用的全部合法物品 ID 列表（`minecraft:...`），供管理后台自动补全使用。 |

### Web 可热更新配置字段（`/api/admin/config`）

`GET /api/admin/config` 返回且 `POST /api/admin/config` 接受的字段如下：

`serverName`、`whitelistMode`（`web_auth`/`static`/`off`）、`webAuthWindowMinutes`（`1–1440`）、`autoCreateUserOnJoin`、`floodgatePrefix`（最长 8 字符）、`signInEnabled`、`signTimezoneOffsetHours`（`-12` 至 `14`）、`signBasePoints`、`signStreakBonusPerDay`、`signMaxStreakBonus`、`shopEnabled`、`maxItemAmount`（`1–100000`）、`couponEnabled`、`leaderboardEnabled`、`allowRegistration`、`requireActivation`（默认 `true`）、`announcementEnabled`、`announcementLevel`（`info`/`warning`/`important`）、`announcementTitle`、`announcementContent`。

### 管理员操作示例 / Admin API Example

```sh
# 1. 管理员登录
curl -sS -c admin.cookies -X POST 'http://127.0.0.1:8080/api/admin/login' \
  -H 'Content-Type: application/json' \
  --data '{"username":"admin","password":"YourStrongPassword"}'

# 2. 一键开启每日签到与积分商城
curl -sS -b admin.cookies -X POST 'http://127.0.0.1:8080/api/admin/config' \
  -H 'Content-Type: application/json' \
  --data '{"signInEnabled":true,"shopEnabled":true}'

# 3. 生成一个包含多物品的礼包兑换码
curl -sS -b admin.cookies -X POST 'http://127.0.0.1:8080/api/admin/coupons' \
  -H 'Content-Type: application/json' \
  --data '{"validDays":14,"oneTimeUse":true,"items":[{"itemId":"minecraft:diamond","amount":5},{"itemId":"minecraft:golden_apple","amount":3}]}'
```

## 常见 HTTP 状态码 / Common Status Codes

| 状态码 | 含义 |
| --- | --- |
| `200` | 请求处理成功（返回 JSON 含 `success: true`） |
| `400` | 请求体格式错误、参数不合法、物品 ID 无法识别或业务规则拒绝（如积分不足、重复签到、兑换码无效） |
| `401` | 未登录、会话已过期/已吊销或账号密码错误 |
| `403` | 跨站 CSRF 拦截、模块/注册未开启、反代场景禁止初始化、或账号已被封禁 |
| `404` | 接口路径、目标玩家、商品或兑换码不存在 |
| `429` | 触发登录或注册防爆破锁定，需等待冷却后重试 |
| `500` | 服务器内部异常（请查看 Minecraft 服务端控制台日志） |

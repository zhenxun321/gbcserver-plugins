# GBCServerPlugin v0.4.0

GBCServerPlugin 是面向小型 Minecraft Java 服务器的全平台 **Gbcserver-Go 轻量便携版**，默认采用**零依赖多文件原子 JSON 存储**，支持外置可选 SQLite 后端与双向无损迁移，在 `v0.4.0` 中全面重构了内嵌 Web 门户与管理员控制台。9 个独立发行 JAR 完整覆盖 **Bukkit / Spigot / Paper / Purpur / Leaves / Folia（`1.8.8` – `26.4.1`）**、**Sponge（API 7 / 8 / 14）** 与 **Fabric / Forge / NeoForge（`1.20.1` / `1.21.1`）**。

GBCServerPlugin is the lightweight portable edition of **Gbcserver-Go** for small Minecraft Java servers, defaulting to **zero-dependency multi-file atomic JSON storage** with an optional external SQLite backend, lossless bidirectional migration, and in `v0.4.0` a ground-up redesign of the embedded Player Portal and Admin Console. All 9 dedicated edition JARs cover **Bukkit / Spigot / Paper / Purpur / Leaves / Folia (`1.8.8` – `26.4.1`)**, **Sponge (API 7 / 8 / 14)**, and **Fabric / Forge / NeoForge (`1.20.1` / `1.21.1`)**.

## 发行版矩阵 / Edition Matrix

| 发行 JAR（`target/dist/`） | 目标服务端 / Loader | 支持 MC 版本 | Java 要求 | 存放目录 / 数据目录 |
| --- | --- | --- | --- | --- |
| `GBCServerPlugin-0.4.0-bukkit-1.13-26.4.1.jar` | Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** | `1.13` – `26.4.1` | Java 8 – 21+ | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.4.0-bukkit-legacy-1.8.8-1.12.2.jar` | Bukkit / Spigot / Paper（Legacy） | `1.8.8` – `1.12.2` | Java 8 – 21 | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.4.0-sponge-api7-1.12.2.jar` | SpongeForge / SpongeVanilla（API 7.4） | `1.12.2` | Java 8 | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-sponge-api8-1.16.5.jar` | SpongeForge / SpongeVanilla（API 8.2） | `1.16.5` | Java 8 – 17 | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-sponge-api14-1.21.4.jar` | SpongeForge / SpongeNeo / SpongeVanilla（API 14） | `1.21.4` | Java 21+ | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-fabric-1.20.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-fabric-1.21.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-forge-1.20.1.jar` | Forge（`47.x`，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.4.0-neoforge-1.21.1.jar` | NeoForge（`21.1.x`，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |

## 更新日志

### Web 门户与管理后台全面重构（v0.4.0）

- [安全] **彻底隔离玩家门户与管理端入口**：移除玩家端页面中的管理端跳转链接，登录页与玩家控制台完全不暴露 `web.admin-path`，管理员仅通过独立路径直接访问控制台。
- [界面] **全面迁移 `gbcserver-go` Material 3 视觉体系**：引入浅色/深色主题无缝切换、响应式左侧栏 + 顶栏外壳布局、模态弹窗、Toast 通知、移动端抽屉导航及离线 FontAwesome 图标（woff2 精简打包）；页面品牌标题固定为 `GBC Minecraft Server`（中英文统一）。
- [注册] **玩家自助注册默认需管理员激活（可热开关）**：在 `config.yml` 新增 `web.require-activation`（默认 `true`，支持管理端「运行配置」在线切换），开启后自助注册账号默认为 `inactive` 待激活状态，需管理员激活后方可登录。
- [公告] **新增可热更新的系统公告模块**：在 `config.yml` 新增 `announcement.*` 配置段（支持旧版本升级自动补齐）与管理端「运行配置」可视化编辑，玩家端通过顶栏铃铛、未读红点与弹窗实时接收 `info` / `warning` / `important` 三级公告。
- [玩家] **重构玩家门户体验**：登录后首页集成白名单进服授权卡片（新增 `POST /api/player/refresh-auth` 一键刷新授权）、服务器实时状态与在线玩家标签、签到记录与快捷入口；积分商城支持搜索与弹窗确认兑换。
- [管理] **升级管理员控制台与后端能力**：新增总览统计卡片（`GET /api/admin/overview`）、玩家用户名/UUID 搜索与状态筛选（`GET /api/admin/users?q=&status=`）、商城商品就地编辑（`POST /api/admin/shop/update`）、自定义模态框替代原生 `prompt`/`confirm`，以及静态资源白名单缓存路由。
- [国际化] **完善中英双语 I18N 与校验门禁**：`scripts/check-i18n.cjs` 扩展覆盖外置 `player.js`、`admin.js`、`theme.js`、`interaction-effects.js`，全量零缺失校验通过。

### 升级自动同步配置项与文档修正（v0.3.1）

- [配置] **全平台新增 `config.yml` 版本升级自动同步补齐（覆盖全部 9 个发行版）**：`ConfigStore.YamlFileConfigStore.syncMissingDefaults()` 在插件启动时自动比对磁盘 `config.yml` 与内置默认模板；无缺失项时幂等跳过，存在新版本配置项时自动备份旧配置至 `config.yml.bak`，按模板注释与顺序无损补齐新增可配置项，同时完整保留用户原有配置值与自定义键。
- [兼容] **升级补齐保护 `v0.2.0` 老版 SQLite 数据**：通过 `StorageFactory.buildConfigSyncOverrides()` 先判旧库再补齐配置——从 `v0.2.0` 升级且存在非空 `gbcserver.db` 时自动将 `database.type` 补齐为 `"sqlite"`（而非覆盖为 `"json"`），同时补齐 `database.json-dir` 与 `database.sqlite.*`。
- [文档] **修正存储文件说明**：同步更新 `docs/deployment.md` 数据目录表（补充 `data/` 5 个 JSON 文件、`libs/` 与自动备份说明）及发布说明中的 JSON 文件名。
- [测试] **补全配置升级同步单测**：`ConfigStoreTest` 增至 3 项用例（全仓库 24/24 项单元测试与 I18N 校验全部通过）。

### 零依赖 JSON 默认存储与极简瘦身（v0.3.0）

- [架构] **新增 `GbcRepository` 存储抽象层与默认多文件原子 JSON 存储（`database.type: "json"`）**：按业务拆分为 `data/` 目录下 5 个文件（`users.json`、`shop_items.json`、`coupons.json`、`pending_deliveries.json`、`admin.json`），采用单锁串行化内存快照 + `tmp -> fsync -> .bak` 原子落盘与损坏自动回退恢复，关键账务立即同步落盘，高频在线时长随定时 `flush()` 与停服批量落盘。
- [瘦身] **全面移除 7 个 Sponge / Mod 发行版内置的 13 MB `sqlite-jdbc`**：发行 JAR 体积由约 13.2 MiB 骤降至 **~370–378 KB**（缩减 ~97%）。
- [存储] **保留 SQLite 作为可选外置后端（`database.type: "sqlite"`）**：新增三级 `SqliteDriverLoader`（服务端内置驱动 → `libs/sqlite-jdbc-*.jar` → 可选 SHA-256 校验自动下载）及全平台 `/gbc admin db status|migrate <json|sqlite>` 指令。

## Changelog

### Complete Web Portal & Admin Console Overhaul (v0.4.0)

- [Security] **Strict Player/Admin Entry Isolation**: Removed the admin link from the player portal; neither the login page nor the player dashboard exposes `web.admin-path`.
- [UI/UX] **Migrated `gbcserver-go` Material 3 Design System**: Added light/dark theme toggle, responsive sidebar + topbar shell, custom modals, toast notifications, mobile drawer navigation, offline FontAwesome (`woff2`), and unified `GBC Minecraft Server` branding across Chinese and English.
- [Registration] **Admin Activation Required by Default (Hot-Toggleable)**: Added `web.require-activation` (default `true`, toggleable in Admin Runtime Config) so self-registered player accounts start in `inactive` status until activated by an administrator.
- [Announcement] **Hot-Reloadable System Announcements**: Added `announcement.*` keys in `config.yml` (auto-synced on upgrade) and visual editing in Admin Runtime Config, paired with a player-side notification bell, unread dot, and modal (`info` / `warning` / `important`).
- [Player] **Redesigned Player Portal**: Integrated whitelist join authorization card with one-click refresh (`POST /api/player/refresh-auth`), live server status and online player chips on the overview page, check-in history, and searchable shop with purchase confirmation modal.
- [Admin] **Upgraded Admin Console & APIs**: Added overview stats (`GET /api/admin/overview`), player search & status filters (`GET /api/admin/users?q=&status=`), in-place shop item editing (`POST /api/admin/shop/update`), custom action/confirm modals, and whitelisted static asset caching.
- [I18N] **Complete Bilingual I18N Gate**: Extended `scripts/check-i18n.cjs` to scan external JS bundles (`player.js`, `admin.js`, `theme.js`, `interaction-effects.js`) with 0 missing strings.

### Automatic Config Schema Sync on Upgrade & Docs Fix (v0.3.1)

- [Config] **Added cross-platform `config.yml` automatic upgrade sync across all 9 editions**: `ConfigStore.YamlFileConfigStore.syncMissingDefaults()` compares on-disk `config.yml` against `/default-config.yml` on startup. When no keys are missing it is a no-op; when new options exist, it backs up `config.yml.bak`, renders the latest commented template with all existing user values and extra custom keys preserved, and atomically replaces `config.yml`.
- [Compatibility] **Preserves legacy `v0.2.0` SQLite installations during sync**: `StorageFactory.buildConfigSyncOverrides()` inspects existing `gbcserver.db` before syncing so upgraded `v0.2.0` servers receive `database.type: "sqlite"` alongside `database.json-dir` and `database.sqlite.*` instead of being switched to JSON.
- [Docs] **Updated storage layout documentation**: Aligned `docs/deployment.md` and release notes with the actual 5 JSON files (`users.json`, `shop_items.json`, `coupons.json`, `pending_deliveries.json`, `admin.json`) and `libs/`.
- [Tests] **Expanded `ConfigStoreTest`**: Added legacy SQLite sync, fresh JSON sync, and idempotency tests (24/24 unit tests and i18n checks passing).

### Zero-Dependency JSON Storage & ~97% JAR Size Reduction (v0.3.0)

- [Architecture] **Introduced `GbcRepository` and default multi-file atomic JSON storage (`database.type: "json"`)** under `data/` with `tmp -> fsync -> .bak` atomic persistence, removing bundled 13 MB `sqlite-jdbc` from all 7 Sponge / Mod JARs while retaining optional external SQLite (`database.type: "sqlite"`) and `/gbc admin db status|migrate <json|sqlite>`.

## 安装与升级 / Install & Upgrade

1. 根据服务端类型与 Minecraft 版本，从 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 下载对应发行 JAR。
2. 停服后将 JAR 放入服务端插件目录（Bukkit 系放 `plugins/`，Sponge / Mod 系放 `mods/`，Sponge 8/14 亦可放 `plugins/`），保留原有 `config.yml` 及数据文件（`data/` 或 v0.2.0 的 `gbcserver.db`），重新启动服务器即可。
   - 升级重启时插件会自动向已有 `config.yml` 补齐新版本新增的配置项（并将旧文件备份为 `config.yml.bak`）；若从 v0.2.0 升级且存在非空 `gbcserver.db`，会自动保留 `database.type: "sqlite"`。
3. 首次安装请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download the matching edition JAR from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), place it into `plugins/` (Bukkit family) or `mods/` (Sponge / Fabric / Forge / NeoForge; Sponge 8/14 also supports `plugins/`) while keeping your existing `config.yml` and data (`data/` or v0.2.0 `gbcserver.db`), and restart. On upgrade, newly added options are automatically synced into `config.yml` (backing up `config.yml.bak`) while preserving legacy v0.2.0 SQLite databases. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

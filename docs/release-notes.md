# GBCServerPlugin v0.3.0

GBCServerPlugin 是面向小型 Minecraft Java 服务器的全平台 **Gbcserver-Go 轻量便携版**，现已全面切换为**默认零依赖多文件原子 JSON 存储**，并支持外置可选 SQLite 后端与双向无损迁移，9 个独立发行 JAR 体积全部缩减至 **~370–450 KB**，完整覆盖 **Bukkit / Spigot / Paper / Purpur / Leaves / Folia（`1.8.8` – `26.4.1`）**、**Sponge（API 7 / 8 / 14）** 与 **Fabric / Forge / NeoForge（`1.20.1` / `1.21.1`）**。

GBCServerPlugin is the lightweight portable edition of **Gbcserver-Go** for small Minecraft Java servers, now defaulting to **zero-dependency multi-file atomic JSON storage** with an optional external SQLite backend and lossless bidirectional migration. All 9 dedicated edition JARs are now **~370–450 KB**, covering **Bukkit / Spigot / Paper / Purpur / Leaves / Folia (`1.8.8` – `26.4.1`)**, **Sponge (API 7 / 8 / 14)**, and **Fabric / Forge / NeoForge (`1.20.1` / `1.21.1`)**.

## 发行版矩阵 / Edition Matrix

| 发行 JAR（`target/dist/`） | 目标服务端 / Loader | 支持 MC 版本 | Java 要求 | 存放目录 / 数据目录 |
| --- | --- | --- | --- | --- |
| `GBCServerPlugin-0.3.0-bukkit-1.13-26.4.1.jar` | Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** | `1.13` – `26.4.1` | Java 8 – 21+ | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.3.0-bukkit-legacy-1.8.8-1.12.2.jar` | Bukkit / Spigot / Paper（Legacy） | `1.8.8` – `1.12.2` | Java 8 – 21 | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.3.0-sponge-api7-1.12.2.jar` | SpongeForge / SpongeVanilla（API 7.4） | `1.12.2` | Java 8 | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-sponge-api8-1.16.5.jar` | SpongeForge / SpongeVanilla（API 8.2） | `1.16.5` | Java 8 – 17 | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-sponge-api14-1.21.4.jar` | SpongeForge / SpongeNeo / SpongeVanilla（API 14） | `1.21.4` | Java 21+ | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-fabric-1.20.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-fabric-1.21.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-forge-1.20.1.jar` | Forge（`47.x`，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-neoforge-1.21.1.jar` | NeoForge（`21.1.x`，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |

## 更新日志

### 零依赖 JSON 默认存储与极简瘦身（v0.3.0）

- [架构] **新增 `GbcRepository` 存储抽象层与默认多文件原子 JSON 存储（`database.type: "json"`）**：按业务拆分为 `data/` 目录下 5 个文件（`users.json`、`shop_items.json`、`coupons.json`、`deliveries.json`、`meta.json`），采用 `ReentrantReadWriteLock` 内存快照 + `tmp -> fsync -> .bak` 原子落盘与损坏自动回退恢复，并支持 `flush-delay-ms` 写合并与关键账务（发货、兑换、积分变更）立即同步落盘。
- [瘦身] **全面移除 7 个 Sponge / Mod 发行版内置的 13 MB `sqlite-jdbc`**：Sponge API 7/8/14 与 Fabric/Forge/NeoForge 发行 JAR 体积由约 13.2 MiB 骤降至 **~367–375 KB**（缩减 ~97%），同时 `scripts/verify-dist.ps1` 增加 2 MiB 上限与零 `org/sqlite/` 内嵌门禁校验。
- [存储] **保留 SQLite 作为可选外置后端（`database.type: "sqlite"`）**：新增三级 `SqliteDriverLoader`（复用服务端内置驱动 → 加载 `libs/sqlite-jdbc-*.jar` → 可选开启 `database.sqlite.auto-download: true` 从 Maven Central 下载并强校验 SHA-256）；从 v0.2.0 升级且目录中存在非空 `gbcserver.db`（且无 `data/`）时自动兼容沿用 SQLite，零迁移破坏。
- [指令] **全平台新增存储管理与迁移指令**：Bukkit、Bukkit-Legacy、Sponge 及 Fabric/Forge/NeoForge 均支持 `/gbc admin db status`（查看当前后端与路径）及 `/gbc admin db migrate <json|sqlite>`（`StorageMigrator` 全量无损互迁）。
- [测试] **新增 `JsonRepositoryTest`**：覆盖原子写入、`.bak` 损坏恢复、v0.2.0 SQLite 自动兼容检测与 JSON↔SQLite 双向无损迁移，全仓库 22/22 项单元测试与 I18N 校验全部通过。

### 多平台高/低版本拓展（v0.2.0）

- [架构] **重构为 6 模块 Maven + 4 模块 Gradle 工程**：抽离平台无关核心模块 `core`，按兼容边界拆分为 9 个独立发行 JAR（Bukkit Modern/Legacy、Sponge API 7/8/14、Fabric/Forge/NeoForge 1.20.1/1.21.1）。
- [兼容] **高版本 MC 兼容至 `26.4.1`，低版本向下兼容至 `1.8.8`**：提供完整内嵌 Web 门户、白名单拦截、离线补发、`/coupon`、商城 GUI / 聊天栏购买与 `scripts/verify-dist.ps1` 全量校验。

## Changelog

### Zero-Dependency JSON Storage & ~97% JAR Size Reduction (v0.3.0)

- [Architecture] **Introduced `GbcRepository` abstraction and default multi-file atomic JSON storage (`database.type: "json"`)**: Splits state into 5 files under `data/` (`users.json`, `shop_items.json`, `coupons.json`, `deliveries.json`, `meta.json`) backed by `ReentrantReadWriteLock` in-memory snapshots, `tmp -> fsync -> .bak` atomic persistence with crash/corruption recovery, configurable `flush-delay-ms` write coalescing, and immediate synchronous flush for critical mutations (deliveries, redemptions, points).
- [Size] **Removed bundled 13 MB `sqlite-jdbc` from all 7 Sponge / Mod editions**: Shrunk Sponge API 7/8/14 and Fabric/Forge/NeoForge JARs from ~13.2 MiB down to **~367–375 KB** (~97% reduction), enforced by `scripts/verify-dist.ps1` with a 2 MiB ceiling and zero embedded `org/sqlite/` entries.
- [Storage] **Retained SQLite as an optional external backend (`database.type: "sqlite"`)**: Added 3-tier `SqliteDriverLoader` (server classpath → `libs/sqlite-jdbc-*.jar` → opt-in `database.sqlite.auto-download: true` with SHA-256 verification). Upgrading from v0.2.0 with an existing non-empty `gbcserver.db` (and no `data/`) automatically stays on SQLite without data loss.
- [Commands] **Added cross-platform storage inspection and migration commands**: Added `/gbc admin db status` and `/gbc admin db migrate <json|sqlite>` across Bukkit, Bukkit-Legacy, Sponge, Fabric, Forge, and NeoForge via `StorageMigrator`.
- [Tests] **Added `JsonRepositoryTest`**: Covers atomic persistence, `.bak` recovery, legacy v0.2.0 SQLite auto-detection, and lossless JSON↔SQLite migration (22/22 unit tests and i18n checks passing).

### Multi-Platform & Extended MC Version Support (v0.2.0)

- [Architecture] **Refactored into a 6-module Maven + 4-module Gradle project**: Extracted platform-neutral `core` and delivered 9 edition JARs covering Bukkit (`1.8.8`–`26.4.1`), Sponge (API 7/8/14), and Fabric/Forge/NeoForge (`1.20.1`/`1.21.1`).

## 安装与升级 / Install & Upgrade

1. 根据服务端类型与 Minecraft 版本，从 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 下载对应发行 JAR。
2. 停服后将 JAR 放入服务端插件目录（Bukkit 系放 `plugins/`，Sponge / Mod 系放 `mods/`，Sponge 8/14 亦可放 `plugins/`），保留原有 `config.yml` 及数据文件（`data/` 或 v0.2.0 的 `gbcserver.db`），重新启动服务器即可。
   - 若从 v0.2.0 升级且目录存在非空 `gbcserver.db`，插件将自动沿用 SQLite；如需切换至零依赖 JSON 存储，可在控制台执行 `/gbc admin db migrate json` 后按提示修改 `config.yml` 并重启。
3. 首次安装请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download the matching edition JAR from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), place it into `plugins/` (Bukkit family) or `mods/` (Sponge / Fabric / Forge / NeoForge; Sponge 8/14 also supports `plugins/`) while keeping your existing `config.yml` and data (`data/` or v0.2.0 `gbcserver.db`), and restart. Upgrading from v0.2.0 automatically preserves SQLite if a non-empty `gbcserver.db` exists; run `/gbc admin db migrate json` to switch to JSON storage. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

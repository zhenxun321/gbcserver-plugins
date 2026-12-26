# GBCServerPlugin v0.2.0

GBCServerPlugin 是面向小型 Minecraft Java 服务器的全平台 **Gbcserver-Go 轻量便携版**，现已支持 **Bukkit / Spigot / Paper / Purpur / Leaves / Folia（`1.8.8` – `26.4.1`）**、**Sponge（API 7 / 8 / 14）** 与 **Fabric / Forge / NeoForge（`1.20.1` / `1.21.1`）**，按兼容边界拆分为 **9 个独立发行 JAR**，每个 JAR 均内置白名单授权、内嵌 Web 门户/后台、每日签到、积分商城、物品兑换码与排行榜功能。

GBCServerPlugin is the lightweight portable edition of **Gbcserver-Go** for small Minecraft Java servers, now supporting **Bukkit / Spigot / Paper / Purpur / Leaves / Folia (`1.8.8` – `26.4.1`)**, **Sponge (API 7 / 8 / 14)**, and **Fabric / Forge / NeoForge (`1.20.1` / `1.21.1`)** across **9 dedicated edition JARs**, bundling whitelist authorization, an embedded Web portal/admin panel, daily check-ins, a points shop, coupons, and leaderboards.

## 发行版矩阵 / Edition Matrix

| 发行 JAR（`target/dist/`） | 目标服务端 / Loader | 支持 MC 版本 | Java 要求 | 存放目录 / 数据目录 |
| --- | --- | --- | --- | --- |
| `GBCServerPlugin-0.2.0-bukkit-1.13-26.4.1.jar` | Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** | `1.13` – `26.4.1` | Java 8 – 21+ | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.2.0-bukkit-legacy-1.8.8-1.12.2.jar` | Bukkit / Spigot / Paper（Legacy） | `1.8.8` – `1.12.2` | Java 8 – 21 | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.2.0-sponge-api7-1.12.2.jar` | SpongeForge / SpongeVanilla（API 7.4） | `1.12.2` | Java 8 | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-sponge-api8-1.16.5.jar` | SpongeForge / SpongeVanilla（API 8.2） | `1.16.5` | Java 8 – 17 | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-sponge-api14-1.21.4.jar` | SpongeForge / SpongeNeo / SpongeVanilla（API 14） | `1.21.4` | Java 21+ | `mods/` 或 `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-fabric-1.20.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-fabric-1.21.1.jar` | Fabric（需 Fabric API，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-forge-1.20.1.jar` | Forge（`47.x`，纯服务端模组） | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.2.0-neoforge-1.21.1.jar` | NeoForge（`21.1.x`，纯服务端模组） | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |

## 更新日志

### 多平台高/低版本拓展（v0.2.0）

- [架构] **重构为 6 模块 Maven 工程**：新增平台无关核心模块 `core`（配置抽象 `ConfigStore`/`YamlFileConfigStore`、共享业务逻辑 `GbcService`、`DatabaseManager`、`EmbeddedWebServer` 与 Sponge 共享运行时 `PortableRuntime`），以及 `bukkit`、`bukkit-legacy`、`sponge-api7`、`sponge-api8`、`sponge-api14` 五个独立打包模块，统一输出至 `target/dist/`。
- [兼容] **高版本 MC 兼容至 `26.4.1`**：现代 Bukkit 版（`bukkit`）在 `ItemDeliveryService` 中新增 `Registry.MATERIAL` 反射回退，确保 `1.20.4`–`26.4.1` 物品解析与发货稳定；继续保持 `api-version: '1.13'`、`folia-supported: true` 与 Java 8 字节码。
- [兼容] **新增低版本 Bukkit 独立发行版（`1.8.8` – `1.12.2`）**：`bukkit-legacy` 模块不声明 `api-version`，支持旧版 `MATERIAL` 与 `MATERIAL:data` 物品格式，兼容 `1.8.8` 背包槽位接口（规避 `1.9+` 的 `getStorageContents()` 与 `1.13+` 的 `getKey()`），提供完整箱子 GUI 商城与内嵌 Web 门户。
- [兼容] **新增 Sponge API 7 / 8 / 14 三个独立发行版**：分别适配 MC `1.12.2`（API 7.4，含 `mcmod.info`）、`1.16.5`（API 8.2，含 `META-INF/sponge_plugins.json`）与 `1.21.4`（API 14 / Java 21，含 `META-INF/sponge_plugins.json`）；内置 `sqlite-jdbc`（不重定位 `org.sqlite` 以保障 JNI 加载，排除 `slf4j-api` 防冲突），提供完整内嵌 Web 门户、白名单拦截、离线补发、`/coupon` 以及游戏内 `/gbc shop`（列表查看）与 `/gbc buy <商品ID>` 购买指令。
- [兼容] **新增 Fabric / Forge / NeoForge 三大模组加载器 4 个独立发行版**：精简覆盖 `fabric-1.20.1`（Java 17）、`fabric-1.21.1`（Java 21）、`forge-1.20.1`（Java 17）与 `neoforge-1.21.1`（Java 21），全部基于 `PortablePlatform` + `PortableRuntime` 共享 `core` 核心逻辑与内嵌 Web 资源，内置 `sqlite-jdbc`（不重定位 `org.sqlite`、排除 `slf4j-api` 与 `module-info.class`），放入 `mods/` 即用，数据目录统一为 `config/gbcserverplugin/`；提供 `mods/build-mods.ps1` / `build-mods.sh`（自动局部拉取 Gradle 8.10.2 至 `~/.gbc-toolchains/`，绝不注册环境变量）与 `scripts/verify-dist.ps1` 全量 9 包二次校验脚本。
- [测试] **补全核心配置单测**：新增 `ConfigStoreTest`，与 `GbcServiceTest` 合计 18/18 项单元测试全部通过。

## Changelog

### Multi-Platform & Extended MC Version Support (v0.2.0)

- [Architecture] **Refactored into a 6-module Maven + 4-module Gradle project**: Extracted platform-neutral `core` (`ConfigStore`/`YamlFileConfigStore`, `GbcService`, `DatabaseManager`, `EmbeddedWebServer`, and `PortableRuntime`) alongside five Maven platform modules (`bukkit`, `bukkit-legacy`, `sponge-api7`, `sponge-api8`, `sponge-api14`) and four Gradle mod loader modules (`fabric-1.20.1`, `fabric-1.21.1`, `forge-1.20.1`, `neoforge-1.21.1`), producing 9 ready-to-deploy JARs under `target/dist/`.
- [Compatibility] **Extended Modern Bukkit support up to MC `26.4.1`**: Added `Registry.MATERIAL` reflection fallback in `ItemDeliveryService` for `1.20.4`–`26.4.1` while retaining `api-version: '1.13'`, `folia-supported: true`, and Java 8 bytecode.
- [Compatibility] **Added Legacy Bukkit edition (`1.8.8` – `1.12.2`)**: Dedicated `bukkit-legacy` JAR omitting `api-version`, supporting `MATERIAL` and `MATERIAL:data` item IDs, and avoiding 1.9+/1.12+/1.13+ inventory/material APIs.
- [Compatibility] **Added Sponge API 7 / 8 / 14 editions**: Dedicated JARs for MC `1.12.2` (API 7.4 with `mcmod.info`), `1.16.5` (API 8.2), and `1.21.4` (API 14 / Java 21), bundling `sqlite-jdbc` (unrelocated for JNI, `slf4j-api` excluded) with full embedded Web portal, whitelist enforcement, pending deliveries, `/coupon`, `/gbc shop`, and `/gbc buy <itemId>`.
- [Compatibility] **Added Fabric / Forge / NeoForge mod editions (4 streamlined JARs)**: Covers `fabric-1.20.1` (Java 17), `fabric-1.21.1` (Java 21), `forge-1.20.1` (Java 17), and `neoforge-1.21.1` (Java 21) via `PortablePlatform` + `PortableRuntime`, embedding `sqlite-jdbc` (unrelocated `org.sqlite`, `slf4j-api` and `module-info.class` excluded) with data stored under `config/gbcserverplugin/`. Includes `mods/build-mods.ps1` / `build-mods.sh` (auto-fetches Gradle 8.10.2 locally to `~/.gbc-toolchains/` without touching environment variables) and `scripts/verify-dist.ps1` for 9-JAR verification.
- [Tests] **Added `ConfigStoreTest`**: 18/18 unit tests passing across `core` and `bukkit`.

## 安装与升级 / Install & Upgrade

1. 根据服务端类型与 Minecraft 版本，从 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 下载对应发行 JAR。
2. 停服后将 JAR 放入服务端插件目录（Bukkit 系放 `plugins/`，Sponge 放 `mods/` 或 `plugins/`），保留原有 `config.yml` 与 `gbcserver.db`，重新启动服务器即可。
3. 首次安装请在服务端控制台执行 `/gbc admin webpass admin 你的强密码` 初始化管理后台账号。

English: Download the matching edition JAR from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), place it into `plugins/` (Bukkit family) or `mods/`/`plugins/` (Sponge) while keeping your existing `config.yml` and `gbcserver.db`, and restart the server. For fresh installations, run `/gbc admin webpass admin YourStrongPassword` in the server console.

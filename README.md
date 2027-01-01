<div align="center">
  <img src="docs/images/logo-readme.png" alt="GBCServerPlugin logo" width="180">
  <h1>GBCServerPlugin</h1>
  <p>面向小型 Minecraft Java 服务器的 Gbcserver-Go 轻量便携版（全平台分包单 JAR 插件 + 内嵌 Web 门户）。</p>
  <p><a href="README.en.md">English</a> | <a href="https://github.com/zhenxun321/gbcserver-plugins/releases">下载与更新日志</a> | <a href="https://github.com/zhenxun321/gbcserver-go">Gbcserver-Go 完整版</a></p>
</div>

GBCServerPlugin 将白名单授权、玩家网页门户、Web 管理后台以及按需开启的每日签到、积分商城、物品兑换码与排行榜集成到单个 Minecraft 插件 JAR 中。无需额外部署 Go / Node.js 服务端、无需配置外部数据库或插件通信令牌，选择对应服务端与版本的发行 JAR 放入插件目录即可运行。

## 能做什么

- **白名单与网页授权（默认开启）**：支持 `web_auth`（网页登录授权进服）、`static`（静态白名单）与 `off`（关闭白名单）三种模式，有效防小号与假冒名
- **内嵌轻量 Web 门户（默认开启）**：基于 JDK 内置 `HttpServer` 提供玩家端（`/`）与管理后台（默认 `/admin`），实时查看在线状态、管理白名单/积分/商品/兑换码与功能开关
- **按需热开关的扩展模块（默认关闭）**：每日签到与连签积分、积分商城（网页 + Bukkit 箱子 GUI / Sponge·Fabric·Forge·NeoForge 指令购买）、物品兑换码（单品/礼包、支持指定玩家与一次性核销）、积分/在线时长排行榜，均可在 `/admin` 一键启停并立即写入 `config.yml` 生效，无需重启服务器
- **离线安全发货与满包保护**：网页兑换商品或兑换码时自动写入离线待发账本，玩家在线立即发放到背包，离线则下次进服自动补发；背包空间不足时安全留存账本并提醒玩家
- **安全与并发加固**：bcrypt 密码哈希、独立隔离的 HttpOnly/SameSite Cookie 会话、同源 CSRF 与 CSP 防护、按 IP 防爆破锁定、反代头防抢注初始化、线程安全状态快照与发货防重入锁
- **全平台与高低版本兼容**：按兼容边界提供 **9 个独立发行 JAR**，完整覆盖 Bukkit / Spigot / Paper / Purpur / Leaves / **Folia**（`1.8.8` – `26.4.1`）、**Sponge**（API 7 / 8 / 14）以及 **Fabric / Forge / NeoForge**（`1.20.1` / `1.21.1`），支持 Geyser/Floodgate 基岩版前缀与子路径反向代理

## 支持平台与发行版矩阵（v0.4.0）

| 发行 JAR（`target/dist/`） | 适用服务端 | 支持 MC 版本 | Java 要求 | 存放目录 / 数据目录 |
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

> **说明**：全部 9 个发行版均默认采用**零依赖多文件原子 JSON 存储**（`data/` 目录，写入前落临时文件 + `fsync` + `.bak` 自动恢复），**单包体积均仅约 400 KB**；不再内置 13 MB 的 `sqlite-jdbc`。如需使用 SQLite，可在 `config.yml` 设置 `database.type: "sqlite"`（Bukkit 系直接复用服务端内置驱动，Sponge/Mod 系将 `sqlite-jdbc-*.jar` 放入 `libs/` 或开启 `database.sqlite.auto-download: true`），并支持 `/gbc admin db migrate <json|sqlite>` 无损互迁。

## 与 Gbcserver-Go 如何选型

| 维度 | GBCServerPlugin（本仓库，轻量便携版） | [Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go)（完整服务端版） |
| --- | --- | --- |
| 部署形态 | 单个 Minecraft 插件 JAR（约 400 KB），默认 JSON 存储 + 可选外置 SQLite 与内嵌 Web | 独立 Go 服务端 + `GBCPlugin` 游戏插件 |
| 适用场景 | 单台小型/亲友 Minecraft 服务器，追求零运维开箱即用 | 中大型单服或 **L2 多服务器统一控制台** |
| 核心功能 | 白名单、Web 门户/后台、签到、商城、兑换码、排行榜 | 完整网页门户、签到、商城、兑换码、分服物品库同步 |
| 进阶运维 | 轻量化，不内置邮件/告警/多服 | 7 天服务器状态监控、SMTP 邮件与模板、Webhook 告警、管理员 TOTP 2FA、在线热备与跨公网插件网关 |

> 如果你只需要给一台小型服务器快速加上白名单网页授权、签到、商城和兑换码，直接使用本插件即可；若后续需要多服统一管理、邮件验证、离线告警或独立高性能 Web 服务，可选择 [Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go)。

## 快速开始（3 步上手）

1. **下载并安装对应发行版插件**  
   前往 [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases) 按上表下载匹配你服务端与 MC 版本的 JAR，放入 `plugins/`（Bukkit 系）或 `mods/`（Sponge / Fabric / Forge / NeoForge；Sponge 8/14 亦可放 `plugins/`）目录后启动服务器。

2. **创建 Web 管理员账号**  
   首次启动后，在**服务端控制台**执行（密码至少 8 位）：

   ```text
   /gbc admin webpass admin 你的强密码
   ```

   > 若在服务器本机且未经过反向代理，也可直接打开 `http://127.0.0.1:8080/admin` 完成首次网页初始化；远程或反代部署请统一使用上述控制台指令。

3. **打开网页开始使用**  
   默认监听本机 `127.0.0.1:8080`：
   - 玩家入口：`http://127.0.0.1:8080/`
   - 管理后台：`http://127.0.0.1:8080/admin`

   如需让玩家通过公网或域名访问，推荐保持 `web.bind-host: "127.0.0.1"` 并前置 Nginx / Caddy 反向代理开启 HTTPS（同时开启 `web.trust-proxy-headers: true`），或在直连场景改为 `0.0.0.0`。详细配置见 [部署与配置指南](docs/deployment.md)。

## 默认策略：开箱即轻

为避免小型服务器初次启用时被多余功能打扰，插件默认只启用白名单与内嵌 Web 入口：

| 模块 | 默认状态 | 开启与管理方式 |
| --- | :---: | --- |
| 白名单与网页授权（`web_auth`） | 默认开启 | `config.yml` 或 `/admin` |
| 内嵌轻量 Web 门户（`/` 与 `/admin`） | 默认开启 | `config.yml`（修改端口/监听地址后执行 `/gbc admin reload` 或重启） |
| 每日签到与积分 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 积分商城（网页 + 游戏内箱子 GUI / Sponge 购买指令） | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 物品兑换码 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 积分 / 在线时长排行榜 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |

在管理后台（`/admin` → **功能与配置**）修改开关后，会自动写入 `config.yml` 并**立即生效，无需重启服务器**；玩家网页端也会自动隐藏未启用的功能页签。

## 白名单三种模式

可在 `config.yml` 的 `whitelist.mode` 或管理后台 `/admin` 中切换：

- **`web_auth`（默认）**：玩家先在网页端登录（或注册），在授权有效期内（默认 30 分钟）即可进服，适合想防小号/假冒名的小型服。
- **`static`**：传统静态白名单，仅状态为启用（`active`）的账号可进服。
- **`off`**：关闭插件白名单，允许任意玩家进服（如需自动为新玩家建档，可开启 `whitelist.auto-create-user-on-join`）。

## 常用指令

### 玩家指令（默认权限 `gbc.use` / `gbc.coupon`，对所有玩家开放）

| 指令 | 说明 | 对应模块 |
| --- | --- | --- |
| `/gbc profile`（别名 `info`） | 查看个人积分、签到记录与在线时长 | 基础 |
| `/gbc passwd <密码>`（别名 `password`） | 首次设置网页门户登录密码（6–72 字节 UTF-8；已设密码且开启 Web 时请前往网页端修改） | 基础 |
| `/gbc claim` | 主动触发领取离线/背包满暂存的待发物品 | 基础 |
| `/gbc sign` | 每日签到领取积分 | 需开启签到 |
| `/gbc shop` | 打开游戏内积分商城箱子 GUI（Sponge 版为聊天栏商品列表） | 需开启商城 |
| `/gbc buy <商品ID>` | Sponge 版游戏内直接购买指定商城商品 | 需开启商城（Sponge） |
| `/gbc top [points\|time]`（别名 `rank`） | 查看积分 / 在线时长排行榜 | 需开启排行榜 |
| `/coupon <兑换码>` | 兑换物品或礼包 | 需开启兑换码 |
| `/gbc help` | 查看指令帮助 | 基础 |

> 主指令别名：`/gbc` 可写作 `/gbcserver`。

### 管理员指令（默认仅 OP / 控制台，权限 `gbc.admin`）

| 指令 | 说明 |
| --- | --- |
| `/gbc admin webpass <用户名> <密码>` | 创建或重置 Web 管理后台账号（密码 8–72 位，立即吊销旧管理会话） |
| `/gbc admin reload` | 热重载 `config.yml`（监听地址与端口未变时不中断 Web 服务） |
| `/gbc admin whitelist <add\|ban\|unban\|del> <玩家>` | 添加、封禁、解封或删除玩家白名单 |
| `/gbc admin points <give\|set> <玩家> <数量>` | 给玩家发放或直接设置积分 |
| `/gbc admin shop add <物品ID> <数量> <积分> <名称>` | 上架商城物品（也可在 `/admin` 网页操作；Legacy 支持 `MATERIAL:data`） |
| `/gbc admin coupon create <物品ID> <数量> [天数] [指定玩家]` | 生成兑换码（也可在 `/admin` 网页操作） |
| `/gbc admin db status` | 查看当前存储后端（`json` / `sqlite`）与数据路径 |
| `/gbc admin db migrate <json\|sqlite>` | 将当前数据无损迁移至另一存储后端（完成后按提示修改 `config.yml` 并重启） |

## 源码构建（6 模块 Maven + 4 模块 Gradle，共 9 发行版）

从源码构建全部 9 个发行 JAR 需要 **JDK 21+** 与 **Maven 3.9+**：

1. **构建 5 个 Bukkit / Sponge 发行版**（`core`、`bukkit`、`bukkit-legacy`、`sponge-api7`、`sponge-api8` 编译目标为 Java 8，`sponge-api14` 编译目标为 Java 21）：

```bash
mvn clean package
```

2. **构建 4 个 Fabric / Forge / NeoForge 模组发行版**（`1.20.1` 目标 Java 17，`1.21.1` 目标 Java 21）：

```powershell
# Windows (PowerShell 7+)
pwsh -NoProfile -File mods/build-mods.ps1

# Linux / macOS
sh mods/build-mods.sh
```

> **局部工具链说明**：若本机未全局安装 Gradle，`build-mods.ps1` / `build-mods.sh` 会自动拉取 **Gradle 8.10.2** 至用户目录 `~/.gbc-toolchains/gradle-8.10.2`（Windows 为 `%USERPROFILE%\.gbc-toolchains\gradle-8.10.2`），**仅在本次命令行执行期调用，绝不注册或修改任何系统/用户环境变量**。

3. **二次校验全部 9 个发行版产物与生成校验和**：

```powershell
pwsh -NoProfile -File scripts/verify-dist.ps1 -UpdateChecksums
```

构建完成后，全部 9 个 Shade 发行版 JAR 及 `SHA256SUMS.txt` 统一输出在 `target/dist/` 目录下。

## 获取帮助

请查看 [发布说明](docs/release-notes.md)、[部署与配置指南](docs/deployment.md)、[API 接口对接说明](docs/api.md)、[OpenAPI 契约](openapi.yaml) 与 [开发协作规范](CONTRIBUTING.md)。

# 开发与协作规范（Contributing Guide）

本规范适用于 `GBCServerPlugin`（`gbcserver-plugins`）开源仓库的长期维护与协作。所有提交与版本发布均需遵守以下架构约束、安全红线与文档同步门禁，避免代码与文档产生漂移。

## 1. 仓库结构与单一真源

- **6 模块 Maven 架构**：
  - `core/`：平台无关核心（`ConfigStore`/`YamlFileConfigStore`、`PluginSettings`、`Models`、`GbcService`、`GbcRepository`/`JsonRepository`/`SqliteRepository`/`StorageFactory`/`SqliteDriverLoader`/`DatabaseManager`、`PasswordUtil`、`EmbeddedWebServer`、`PortablePlatform`、`PortableRuntime`），内置前端资源位于 `core/src/main/resources/web/`，Sponge/Mod 默认配置位于 `core/src/main/resources/default-config.yml`；以 **Java 8**（`release=8`）编译。
  - `bukkit/`：现代 Bukkit 系发行版（Bukkit / Spigot / Paper / Purpur / Leaves / **Folia**，`1.13` – `26.4.1`），基于 Spigot `1.13.2` API + Java 8 字节码，含 `Registry.MATERIAL` 反射回退、`folia-supported: true` 与 `sqlite-jdbc` `provided` 作用域。
  - `bukkit-legacy/`：低版本 Bukkit 系发行版（Bukkit / Spigot / Paper，`1.8.8` – `1.12.2`），基于 Spigot `1.8.8` API + Java 8 字节码，不声明 `api-version`，支持 `MATERIAL` 与 `MATERIAL:data`，规避 `1.9+`/`1.12+`/`1.13+` API。
  - `sponge-api7/`：SpongeAPI `7.4.0`（MC `1.12.2`，Java 8），含 `mcmod.info`，默认零依赖 JSON 存储（不随包内嵌 `sqlite-jdbc`）。
  - `sponge-api8/`：SpongeAPI `8.2.0`（MC `1.16.5`，Java 8），含 `META-INF/sponge_plugins.json`，默认零依赖 JSON 存储（不随包内嵌 `sqlite-jdbc`）。
  - `sponge-api14/`：SpongeAPI `14.0.0`（MC `1.21.4`，Java 21），含 `META-INF/sponge_plugins.json`，默认零依赖 JSON 存储（不随包内嵌 `sqlite-jdbc`）。
- **4 模块 Gradle 模组架构（`mods/`）**：
  - `mods/fabric-1.20.1/`、`mods/fabric-1.21.1/`、`mods/forge-1.20.1/`、`mods/neoforge-1.21.1/`：直接复用 `core/src/main/java` 与 `core/src/main/resources`，通过 `PortablePlatform` + `PortableRuntime` 提供与 Sponge 版一致的完整白名单、内嵌 Web 门户、签到、商城、兑换码与排行榜功能；默认零依赖 JSON 存储（不随包内嵌 `sqlite-jdbc`，排除 `module-info.class`）。
  - `mods/build-mods.ps1` / `mods/build-mods.sh`：若未检测到全局 Gradle，自动拉取 Gradle 8.10.2 至 `~/.gbc-toolchains/gradle-8.10.2`，仅命令行调用、绝不注册或修改任何系统/用户环境变量。
- **依赖重定位**：所有发行版均将 `org.json` 与 `org.mindrot` 重定位至 `com.gbc.server.libs.*`，避免与服务端或其他插件冲突。
- **版本号唯一真源**：根 `pom.xml` 及各子模块 `<parent><version>`；`bukkit`/`bukkit-legacy` 的 `plugin.yml` 通过 `${project.version}` 过滤自动同步，Sponge 元数据文件（`mcmod.info` / `sponge_plugins.json`）与 `mods/` 下各模块 `build.gradle` / `fabric.mod.json` / `mods.toml` / `neoforge.mods.toml` / 主类常量及构建脚本在升级版本时须同步更新。
- **用户文档与接口契约**：
  - `README.md` / `README.en.md`
  - `openapi.yaml`
  - `docs/deployment.md`
  - `docs/api.md`
  - `docs/release-notes.md`
  - `docs/images/logo-readme.png`（仅供 README 展示，不打包进 JAR）

## 2. 长期架构与安全红线

1. **轻量便携定位边界**：
   - 默认策略坚持“开箱即轻”：默认仅开启白名单（`web_auth`）与内嵌 Web 入口；签到、商城、兑换码、排行榜默认关闭，由管理员按需在 `config.yml` 或 `/admin` 热开启。
   - 不引入独立进程依赖、外部数据库强依赖或重量级第三方 Web 框架；多服统一控制台、邮件告警与 7 天状态监控归属 [Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go)。
2. **认证、反代与 Web 安全边界**：
   - 玩家会话（`gbc_player_session`）与管理员会话（`gbc_admin_session`）严格隔离，统一使用 `HttpOnly; SameSite=Lax`，并在可信 HTTPS 反代（回环来源 + `trust-proxy-headers: true` + `X-Forwarded-Proto: https`）下附加 `Secure`。
   - 首次网页初始化（`POST /api/admin/setup`）仅允许无代理头的本机回环直连；开启 `web.trust-proxy-headers` 时强制禁止网页初始化，防止公网反代抢注。
   - 公开注册遇到已存在用户名（含管理员预置的无密码白名单记录）必须拒绝，严禁覆盖既有白名单账号。
   - 所有 `POST` 接口必须执行同源 CSRF 校验（`Sec-Fetch-Site` / `Origin`），所有 API 响应附带安全头（`X-Content-Type-Options`、`X-Frame-Options`、`Referrer-Policy`、`Content-Security-Policy`、`Cache-Control: no-store`）。
   - 修改密码、封禁/删除玩家或通过 `/gbc admin webpass` 重置管理员后，必须立即吊销对应内存会话；会话表与防爆破表必须保持容量上限与定时清理。
3. **并发、Folia / Sponge 兼容与数据一致性**：
   - HTTP 工作线程严禁直接调用非线程安全的服务端 API，须通过线程安全快照或主线程缓存元数据访问，并经 `SchedulerCompat`（Bukkit/Folia）或 `PortablePlatform.runMain(...)`（Sponge）调度回主线程/实体线程。
   - 所有涉及积分、库存、签到、兑换码核销与离线待发账本的写入必须通过 `GbcRepository` 在单锁/单事务内原子完成（JSON 后端使用临时文件 + `fsync` + `.bak` 原子替换并在写盘失败时回滚内存，SQLite 后端使用 `DatabaseManager.inTransaction(...)`）；物品发货须持锁至存储核销结束，并在发奖前校验背包空位。
   - 兑换码有效期解析异常或封禁玩家核销必须坚持 fail-closed。
4. **提交禁止项**：
   - 严禁提交运行数据、凭据或本地构建产物（`target/`、`*.db`、`*.db-wal`、`*.db-shm`、`*.jar`）。

## 3. 本地开发与验证

修改 Java 源码、配置或内嵌前端后，提交前请完成 I18N 校验与全量测试打包验证（需 **JDK 21+**、**Maven 3.9+** 与 **Node.js**）：

```bash
node scripts/check-i18n.cjs
mvn clean package
pwsh -NoProfile -File mods/build-mods.ps1
pwsh -NoProfile -File scripts/verify-dist.ps1 -UpdateChecksums
```

确认 `node scripts/check-i18n.cjs` 输出 `Total missing i18n strings: 0`，全部单元测试（`ConfigStoreTest` + `JsonRepositoryTest` + `GbcServiceTest`）通过，且 `target/dist/` 下全部 9 个发行版 JAR 通过 `verify-dist.ps1` 二次校验（字节码版本、重定位 `com.gbc.server.libs.*`、未内嵌 `org.sqlite`、无 `module-info.class` 冲突及对应平台元数据）。

## 4. 文档时效性同步门禁（发版前必查）

凡涉及版本号升级、指令/权限变更、配置项调整或 Web API 增删，必须在同一轮变更中核对并同步以下文件：

- [ ] 根 `pom.xml` 及全部子模块版本号已更新（确认 `plugin.yml` 保持 `${project.version}` 过滤引用，且 `mcmod.info` / `sponge_plugins.json` 版本号已同步）。
- [ ] `openapi.yaml` 的 `info.version`、路径、请求/响应模型与 `EmbeddedWebServer.java`、`Models.java` 一致。
- [ ] `docs/api.md` 已同步新增或变更的接口、Cookie/CSRF 规则、状态码与热更新配置字段。
- [ ] `docs/deployment.md` 已同步 `config.yml` 配置项、多平台目录说明、权限节点、反代配置与运维说明。
- [ ] `docs/release-notes.md` 已更新为当前版本的双语更新日志与安装升级说明。
- [ ] `README.md` 与 `README.en.md` 发行版矩阵、核心特性、指令表与文档链接准确无死链。

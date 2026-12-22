# 开发与协作规范（Contributing Guide）

本规范适用于 `GBCServerPlugin`（`gbcserver-plugins`）开源仓库的长期维护与协作。所有提交与版本发布均需遵守以下架构约束、安全红线与文档同步门禁，避免代码与文档产生漂移。

## 1. 仓库结构与单一真源

- **插件源码与兼容性**：位于 `src/main/java/com/gbc/server/`，基于 **Java 8**（`maven.compiler.release=8`）与 **Spigot 1.13.2 API** 构建，保持零外部 Web 框架依赖（仅 Shade 重定位 `org.json` 与 `jbcrypt` 至 `com.gbc.server.libs.*`，SQLite 驱动使用服务端内置 `sqlite-jdbc` 的 `provided` 作用域），确保兼容 Bukkit / Spigot / Paper / Purpur / Leaves / **Folia**（`1.13+`）。
- **版本号唯一真源**：`pom.xml` 中的 `<version>`（不带 `v` 前缀）；`src/main/resources/plugin.yml` 通过 Maven 资源过滤（`${project.version}`）自动同步，禁止在 `plugin.yml` 中硬编码版本号。
- **内嵌前端与默认配置**：
  - Web 页面与样式位于 `src/main/resources/web/`（`index.html`、`admin.html`、`app.css`），直接随 JAR 打包并通过 `EmbeddedWebServer` 提供服务。
  - 默认配置文件位于 `src/main/resources/config.yml`，须与 `PluginSettings.java` 的字段名、默认值和取值范围严格一致。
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
3. **并发、Folia 兼容与数据一致性**：
   - HTTP 工作线程严禁直接调用非线程安全的 Bukkit API，须通过线程安全快照或主线程缓存元数据访问，并经 `SchedulerCompat` 调度回主线程/实体线程。
   - 所有涉及积分、库存、签到、兑换码核销与离线待发账本的写入必须在 `DatabaseManager.inTransaction(...)` 单事务内原子完成；物品发货须持锁至数据库核销结束，并在发奖前校验背包空位。
   - 兑换码有效期解析异常或封禁玩家核销必须坚持 fail-closed。
4. **提交禁止项**：
   - 严禁提交运行数据、凭据或本地构建产物（`target/`、`*.db`、`*.db-wal`、`*.db-shm`、`*.jar`）。

## 3. 本地开发与验证

修改 Java 源码、配置或内嵌前端后，提交前请完成全量测试与打包验证（需 JDK 8+ 与 Maven 3.6+）：

```bash
mvn clean test package
```

确认全部单元测试通过，且 `target/GBCServerPlugin-<version>.jar` 正常生成（包含 Shade 重定位后的 `com.gbc.server.libs.*`）。

## 4. 文档时效性同步门禁（发版前必查）

凡涉及版本号升级、指令/权限变更、配置项调整或 Web API 增删，必须在同一轮变更中核对并同步以下文件：

- [ ] `pom.xml` 版本号已更新（确认 `plugin.yml` 保持 `${project.version}` 过滤引用）。
- [ ] `openapi.yaml` 的 `info.version`、路径、请求/响应模型与 `EmbeddedWebServer.java`、`Models.java` 一致。
- [ ] `docs/api.md` 已同步新增或变更的接口、Cookie/CSRF 规则、状态码与热更新配置字段。
- [ ] `docs/deployment.md` 已同步 `config.yml` 配置项、权限节点、反代配置与运维说明。
- [ ] `docs/release-notes.md` 已更新为当前版本的双语更新日志与安装升级说明。
- [ ] `README.md` 与 `README.en.md` 核心特性、指令表与文档链接准确无死链。

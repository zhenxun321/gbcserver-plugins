# GBCServerPlugin

面向**小型 Minecraft Java 服务器**的 **Gbcserver-Go 轻量便携版**：装一个插件 JAR，就能直接拥有 **白名单授权、玩家网页门户、管理后台**，以及按需开启的 **每日签到、积分商城、兑换码、排行榜**。

不用另装 Node.js / Go 服务端，不用折腾额外数据库，也不用配置内网通信令牌。

---

## 快速开始（3 步上手）

1. **下载并安装插件**  
   前往 [Releases](../../releases) 下载最新 `GBCServerPlugin-x.x.x.jar`，放入服务端 `plugins/` 目录后启动或重启服务器。

2. **创建 Web 管理员账号**  
   首次启动后，在**服务端控制台**执行（密码至少 8 位）：

   ```text
   /gbc admin webpass admin 你的强密码
   ```

3. **打开网页开始使用**  
   默认监听本机 `8080` 端口：
   - 玩家入口：`http://127.0.0.1:8080/`
   - 管理后台：`http://127.0.0.1:8080/admin`

> 如需让玩家通过公网或域名访问，请将 `config.yml` 中 `web.bind-host` 改为 `0.0.0.0`（内网/直连），或保持 `127.0.0.1` 并前置 Nginx / Caddy 等反向代理（推荐，方便开启 HTTPS）。

---

## 默认策略：开箱即轻

为了避免小型服务器一上来被不需要的功能打扰，插件**默认只启用白名单与内嵌 Web 入口**：

| 模块 | 默认状态 | 开启/管理方式 |
| --- | :---: | --- |
| 白名单与网页授权（`web_auth`） | 默认开启 | `config.yml` 或 `/admin` |
| 内嵌轻量 Web 门户（`/` 与 `/admin`） | 默认开启 | `config.yml`（修改端口/地址需重启） |
| 每日签到与积分 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 积分商城（网页 + 游戏内箱子 GUI） | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 物品兑换码 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |
| 积分 / 在线时长排行榜 | 默认关闭 | `config.yml` 或 `/admin` 一键开启 |

在管理后台（`/admin` → **功能与配置**）修改开关后，会自动写入 `config.yml` 并**立即生效，无需重启服务器**。玩家网页端也会自动隐藏未启用的功能页签。

---

## 支持环境

- **服务端**：Bukkit / Spigot / Paper / Purpur / Leaves / **Folia**（`1.13` 及以上）
- **Java 版本**：Java 8 / 11 / 17 / 21
- **数据存储**：自动在 `plugins/GBCServerPlugin/gbcserver.db` 生成 SQLite 数据库（无需外部数据库）

---

## 白名单三种模式

可在 `config.yml` 的 `whitelist.mode` 或管理后台 `/admin` 中切换：

- **`web_auth`（默认）**：玩家先在网页端登录（或注册），在授权有效期内（默认 30 分钟）即可进服，适合想防小号/假冒名的小型服。
- **`static`**：传统静态白名单，只有状态为启用（`active`）的账号可以进服。
- **`off`**：关闭插件白名单，允许任意玩家进服（如需自动为新玩家建档，可开启 `whitelist.auto-create-user-on-join`）。

---

## 常用指令

### 玩家指令

| 指令 | 说明 | 对应功能 |
| --- | --- | --- |
| `/gbc profile` | 查看个人积分、签到记录与在线时长 | 基础 |
| `/gbc passwd <密码>` | 设置或修改网页门户登录密码 | 基础 |
| `/gbc sign` | 每日签到领取积分 | 需开启签到 |
| `/gbc shop` | 打开游戏内积分商城界面 | 需开启商城 |
| `/gbc top [points\|time]` | 查看积分 / 在线时长排行榜 | 需开启排行榜 |
| `/coupon <兑换码>` | 兑换物品或礼包 | 需开启兑换码 |
| `/gbc help` | 查看帮助信息 | 基础 |

> 别名：`/gbc` 可简写为 `/gbcserver`。默认权限 `gbc.use` 与 `gbc.coupon` 对所有玩家开放。

### 管理员指令（默认仅 OP / 控制台，权限 `gbc.admin`）

| 指令 | 说明 |
| --- | --- |
| `/gbc admin webpass <用户名> <密码>` | 创建或重置 Web 管理后台账号 |
| `/gbc admin reload` | 重载 `config.yml` 配置 |
| `/gbc admin whitelist <add\|ban\|unban\|del> <玩家>` | 添加、封禁、解封或删除玩家白名单 |
| `/gbc admin points <give\|set> <玩家> <数量>` | 给玩家发放或直接设置积分 |
| `/gbc admin shop add <物品ID> <数量> <积分> <名称>` | 上架商城物品（也可在 `/admin` 网页操作） |
| `/gbc admin coupon create <物品ID> <数量> [天数] [指定玩家]` | 生成兑换码（也可在 `/admin` 网页操作） |

---

## 配置项速查（`config.yml`）

首次启动后会在 `plugins/GBCServerPlugin/config.yml` 生成完整配置文件，常用选项如下：

```yaml
# 服务器名称（显示在游戏内提示和网页标题）
server-name: "GBC Minecraft Server"

whitelist:
  mode: "web_auth"            # web_auth / static / off
  web-auth-window-minutes: 30 # 网页登录后可进服的有效时长（分钟）
  auto-create-user-on-join: false

signin:
  enabled: false              # 每日签到开关
  timezone-offset-hours: 8    # 日界线时区（东八区为 8）
  base-points: 10             # 每日基础积分
  streak-bonus-per-day: 2     # 连续签到每日额外奖励
  max-streak-bonus: 20        # 连续签到奖励上限

shop:
  enabled: false              # 积分商城开关
  max-item-amount: 2304       # 单次发货物品数量上限

coupon:
  enabled: false              # 兑换码开关

leaderboard:
  enabled: false              # 排行榜开关

web:
  enabled: true
  bind-host: "127.0.0.1"      # 本机反代填 127.0.0.1，直连公网/局域网填 0.0.0.0
  port: 8080
  admin-path: "/admin"
  allow-registration: true    # 是否允许玩家在网页自助注册
  trust-proxy-headers: false  # 仅在前方有 Nginx/Caddy 且 bind-host 为本机时开启
```

---

## 常见问题

**Q：网页端打不开怎么办？**  
确认 `config.yml` 中 `web.enabled: true`，并检查服务器控制台是否有启动提示（如端口 `8080` 被其他程序占用，修改 `web.port` 后重启）。如果是远程访问，需要同时检查 `web.bind-host` 是否为 `0.0.0.0` 以及防火墙/安全组是否放行对应端口。

**Q：忘记管理后台密码怎么办？**  
在服务端控制台重新执行 `/gbc admin webpass <用户名> <新密码>` 即可覆盖重置（至少 8 位）。

**Q：玩家离线时在网页兑换了商品或兑换码，物品会丢吗？**  
不会。物品会自动写入离线待发账本，等玩家下次进服时自动发放到背包（背包满时也会安全保留待发或提醒）。

**Q：如何备份或迁移数据？**  
直接备份 `plugins/GBCServerPlugin/` 目录（包含 `config.yml` 与 `gbcserver.db`）即可。迁移到新服时停服复制过去再启动。

**Q：支持 Folia 多线程服务端吗？**  
支持。插件已声明 `folia-supported: true`，并内置调度兼容层。

**Q：需要外网反代 HTTPS 怎么配？**  
保持 `web.bind-host: "127.0.0.1"`，把 `web.trust-proxy-headers` 改为 `true`，然后用 Nginx / Caddy 把域名反向代理到 `http://127.0.0.1:8080` 即可。

---

## 从源码构建（开发者）

需要 JDK 8+ 与 Maven 3.6+：

```bash
mvn clean test package
```

构建产物位于 `target/GBCServerPlugin-0.1.0.jar`。

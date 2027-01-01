<div align="center">
  <img src="docs/images/logo-readme.png" alt="GBCServerPlugin logo" width="180">
  <h1>GBCServerPlugin</h1>
  <p>Lightweight, portable edition of Gbcserver-Go for small Minecraft Java servers (multi-platform single-JAR editions + embedded Web portal).</p>
  <p><a href="README.md">简体中文</a> | <a href="https://github.com/zhenxun321/gbcserver-plugins/releases">Downloads & Changelogs</a> | <a href="https://github.com/zhenxun321/gbcserver-go">Gbcserver-Go Full Edition</a></p>
</div>

GBCServerPlugin bundles whitelist authorization, a player Web portal, an administration panel, and opt-in modules for daily check-ins, a points shop, item coupons, and leaderboards into a single Minecraft plugin JAR. No external Go/Node.js daemon, external database, or plugin API token is required—just drop the matching edition JAR into your server's plugin/mod directory and start.

## Features

- **Whitelist & Web Authorization (enabled by default)**: Supports `web_auth` (web login authorization window), `static` (traditional allowlist), and `off` modes to protect small servers from impersonation and alt accounts
- **Embedded Lightweight Web Portal (enabled by default)**: Powered by the JDK built-in `HttpServer`, providing a player portal (`/`) and admin console (default `/admin`) for live server status, whitelist/points/shop/coupon management, and runtime feature toggles
- **Opt-in Modules with Live Toggles (disabled by default)**: Daily check-ins with streak bonuses, points shop (Web + Bukkit chest GUI / Sponge, Fabric, Forge & NeoForge chat purchase command), item/bundle coupons (with optional player binding and one-time redemption), and points/playtime leaderboards—toggleable live from `/admin` and persisted to `config.yml` without restarting
- **Offline Delivery & Full-Inventory Safety**: Web shop purchases and coupon redemptions are recorded in a persistent pending-delivery ledger, delivered immediately when online or automatically upon next join, and safely retained if the player's inventory is full
- **Hardened Security & Concurrency**: bcrypt password hashing, isolated HttpOnly/SameSite Cookie sessions, same-origin CSRF and CSP headers, per-IP brute-force lockout, reverse-proxy anti-hijack setup guard, thread-safe status snapshots, and re-entrancy-safe delivery locking
- **Full Platform & MC Version Coverage**: Distributed as **9 dedicated edition JARs** covering Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** (`1.8.8` – `26.4.1`), **Sponge** (API 7 / 8 / 14), and **Fabric / Forge / NeoForge** (`1.20.1` / `1.21.1`), with Geyser/Floodgate Bedrock prefix and subpath reverse-proxy support

## Supported Platforms & Edition Matrix (v0.3.0)

| Edition JAR (`target/dist/`) | Target Server / Loader | Minecraft Versions | Java Requirement | Install / Data Path |
| --- | --- | --- | --- | --- |
| `GBCServerPlugin-0.3.0-bukkit-1.13-26.4.1.jar` | Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** | `1.13` – `26.4.1` | Java 8 – 21+ | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.3.0-bukkit-legacy-1.8.8-1.12.2.jar` | Bukkit / Spigot / Paper (Legacy) | `1.8.8` – `1.12.2` | Java 8 – 21 | `plugins/` → `plugins/GBCServerPlugin/` |
| `GBCServerPlugin-0.3.0-sponge-api7-1.12.2.jar` | SpongeForge / SpongeVanilla (API 7.4) | `1.12.2` | Java 8 | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-sponge-api8-1.16.5.jar` | SpongeForge / SpongeVanilla (API 8.2) | `1.16.5` | Java 8 – 17 | `mods/` or `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-sponge-api14-1.21.4.jar` | SpongeForge / SpongeNeo / SpongeVanilla (API 14) | `1.21.4` | Java 21+ | `mods/` or `plugins/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-fabric-1.20.1.jar` | Fabric (requires Fabric API, server-only mod) | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-fabric-1.21.1.jar` | Fabric (requires Fabric API, server-only mod) | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-forge-1.20.1.jar` | Forge (`47.x`, server-only mod) | `1.20.1` | Java 17+ | `mods/` → `config/gbcserverplugin/` |
| `GBCServerPlugin-0.3.0-neoforge-1.21.1.jar` | NeoForge (`21.1.x`, server-only mod) | `1.21.1` | Java 21+ | `mods/` → `config/gbcserverplugin/` |

> **Note**: All 9 editions default to **zero-dependency multi-file atomic JSON storage** (`data/` directory with `tmp -> fsync -> .bak` atomic replace & crash recovery), keeping every edition JAR around **~400 KB** without bundling the 13 MB `sqlite-jdbc` driver. SQLite remains available as an optional backend (`database.type: "sqlite"` — Bukkit editions reuse the server-bundled driver, while Sponge/Mod editions load `libs/sqlite-jdbc-*.jar` or support opt-in `database.sqlite.auto-download: true` with SHA-256 verification), with lossless `/gbc admin db migrate <json|sqlite>` support.

## Choosing Between GBCServerPlugin and Gbcserver-Go

| Aspect | GBCServerPlugin (this repo, Lightweight Edition) | [Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go) (Full Server Edition) |
| --- | --- | --- |
| Deployment | Single ~400 KB Minecraft plugin JAR with default JSON storage, optional SQLite & embedded Web | Standalone Go server + unified `GBCPlugin` |
| Best For | Single small / friends Minecraft servers wanting zero-ops setup | Medium-to-large single servers or **L2 multi-server unified consoles** |
| Core Features | Whitelist, Web portal/admin, check-in, shop, coupons, leaderboards | Full Web portal, check-in, shop, coupons, per-server item catalog sync |
| Advanced Ops | Lightweight; no built-in mail, alerts, or multi-server | 7-day status monitoring, SMTP mail & templates, Webhook alerts, Admin TOTP 2FA, online hot backups, public HTTPS plugin gateway |

> Use **GBCServerPlugin** if you want fast, single-JAR whitelist authorization, check-ins, shop, and coupons for a small server. Upgrade to **[Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go)** if you need multi-server management, email verification, outage alerting, or a standalone high-load Web server.

## Quick Start (3 Steps)

1. **Download and install the matching edition**  
   Download the JAR matching your server loader and Minecraft version from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), place it into `plugins/` (Bukkit family) or `mods/` (Sponge / Fabric / Forge / NeoForge; Sponge API 8/14 also supports `plugins/`), and start the server.

2. **Create a Web administrator account**  
   Run the following command in the **server console** (password must be at least 8 characters):

   ```text
   /gbc admin webpass admin YourStrongPassword
   ```

   > On a local machine without a reverse proxy, you may also complete initial setup directly at `http://127.0.0.1:8080/admin`. For remote servers or reverse-proxy setups, always use the console command above.

3. **Open the Web portal**  
   By default, the plugin listens on `127.0.0.1:8080`:
   - Player portal: `http://127.0.0.1:8080/`
   - Admin panel: `http://127.0.0.1:8080/admin`

   For public/domain access, keep `web.bind-host: "127.0.0.1"` behind an HTTPS reverse proxy such as Nginx or Caddy (with `web.trust-proxy-headers: true`), or change `web.bind-host` to `0.0.0.0` for direct access. See the [deployment & configuration guide](docs/deployment.md) for details.

## Lightweight Defaults

To keep small servers clutter-free out of the box, only the whitelist and embedded Web portal are enabled initially:

| Module | Default | How to Enable / Manage |
| --- | :---: | --- |
| Whitelist & Web Auth (`web_auth`) | Enabled | `config.yml` or `/admin` |
| Embedded Web Portal (`/` & `/admin`) | Enabled | `config.yml` (reload via `/gbc admin reload` or restart after host/port changes) |
| Daily Check-in & Points | Disabled | `config.yml` or one-click toggle in `/admin` |
| Points Shop (Web + Bukkit Chest GUI / Sponge command) | Disabled | `config.yml` or one-click toggle in `/admin` |
| Item Coupons | Disabled | `config.yml` or one-click toggle in `/admin` |
| Points / Playtime Leaderboards | Disabled | `config.yml` or one-click toggle in `/admin` |

Toggling modules in `/admin` (**Features & Config**) writes changes to `config.yml` and takes effect **immediately without restarting**. Disabled tabs are automatically hidden from the player Web UI.

## Whitelist Modes

Configure `whitelist.mode` in `config.yml` or via `/admin`:

- **`web_auth` (default)**: Players log in (or register) on the Web portal first and can join the server within the authorization window (default 30 minutes).
- **`static`**: Traditional allowlist—only accounts with `active` status may join.
- **`off`**: Disables plugin whitelist enforcement so any player can join (enable `whitelist.auto-create-user-on-join` to auto-provision profiles on first join).

## Commands

### Player Commands (permissions `gbc.use` / `gbc.coupon`, granted by default)

| Command | Description | Module |
| --- | --- | --- |
| `/gbc profile` (alias `info`) | View points, check-in stats, and playtime | Core |
| `/gbc passwd <password>` (alias `password`) | Set your initial Web portal password (6–72 UTF-8 bytes; use the Web portal to change existing passwords) | Core |
| `/gbc claim` | Manually claim pending offline or full-inventory deliveries | Core |
| `/gbc sign` | Claim daily check-in points | Check-in |
| `/gbc shop` | Open the in-game points shop chest GUI (or list items in chat on Sponge) | Shop |
| `/gbc buy <itemId>` | Purchase a shop item directly via command (Sponge editions) | Shop (Sponge) |
| `/gbc top [points\|time]` (alias `rank`) | View points or playtime leaderboard | Leaderboard |
| `/coupon <code>` | Redeem an item or bundle coupon | Coupon |
| `/gbc help` | Show command help | Core |

> Root command alias: `/gbc` can also be invoked as `/gbcserver`.

### Administrator Commands (OP / Console by default, permission `gbc.admin`)

| Command | Description |
| --- | --- |
| `/gbc admin webpass <username> <password>` | Create or reset the Web admin account (8–72 chars; revokes existing admin sessions) |
| `/gbc admin reload` | Reload `config.yml` (keeps Web server running if host & port are unchanged) |
| `/gbc admin whitelist <add\|ban\|unban\|del> <player>` | Add, ban, unban, or delete a player |
| `/gbc admin points <give\|set> <player> <amount>` | Add/subtract or set player points |
| `/gbc admin shop add <itemId> <amount> <points> <name>` | List a new shop item (also available in `/admin`; Legacy supports `MATERIAL:data`) |
| `/gbc admin coupon create <itemId> <amount> [days] [player]` | Generate a coupon code (also available in `/admin`) |
| `/gbc admin db status` | Show the active storage backend (`json` / `sqlite`) and data path |
| `/gbc admin db migrate <json\|sqlite>` | Losslessly migrate data to the target storage backend (update `config.yml` and restart to switch) |

## Building from Source (6 Maven + 4 Gradle Modules, 9 Editions)

Building all 9 shaded edition JARs requires **JDK 21+** and **Maven 3.9+**:

1. **Build the 5 Bukkit / Sponge editions** (`core`, `bukkit`, `bukkit-legacy`, `sponge-api7`, `sponge-api8` target Java 8 bytecode; `sponge-api14` targets Java 21):

```bash
mvn clean package
```

2. **Build the 4 Fabric / Forge / NeoForge mod editions** (`1.20.1` targets Java 17; `1.21.1` targets Java 21):

```powershell
# Windows (PowerShell 7+)
pwsh -NoProfile -File mods/build-mods.ps1

# Linux / macOS
sh mods/build-mods.sh
```

> **Local Toolchain Note**: If Gradle is not installed globally, `build-mods.ps1` / `build-mods.sh` automatically downloads **Gradle 8.10.2** into `~/.gbc-toolchains/gradle-8.10.2` (`%USERPROFILE%\.gbc-toolchains\gradle-8.10.2` on Windows) for **CLI-only invocation and never registers or modifies any system/user environment variables**.

3. **Verify all 9 edition JARs and update checksums**:

```powershell
pwsh -NoProfile -File scripts/verify-dist.ps1 -UpdateChecksums
```

All 9 shaded edition JARs and `SHA256SUMS.txt` are generated under `target/dist/`.

## Help & Documentation

See the [release notes](docs/release-notes.md), [deployment & configuration guide](docs/deployment.md), [API integration guide](docs/api.md), [OpenAPI specification](openapi.yaml), and [contributing guide](CONTRIBUTING.md).

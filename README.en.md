<div align="center">
  <img src="docs/images/logo-readme.png" alt="GBCServerPlugin logo" width="180">
  <h1>GBCServerPlugin</h1>
  <p>Lightweight, portable edition of Gbcserver-Go for small Minecraft Java servers (single JAR plugin + embedded Web portal).</p>
  <p><a href="README.md">简体中文</a> | <a href="https://github.com/zhenxun321/gbcserver-plugins/releases">Downloads & Changelogs</a> | <a href="https://github.com/zhenxun321/gbcserver-go">Gbcserver-Go Full Edition</a></p>
</div>

GBCServerPlugin bundles whitelist authorization, a player Web portal, an administration panel, and opt-in modules for daily check-ins, a points shop, item coupons, and leaderboards into a single Minecraft plugin JAR. No external Go/Node.js daemon, external database, or plugin API token is required—just drop the JAR into `plugins/` and start your server.

## Features

- **Whitelist & Web Authorization (enabled by default)**: Supports `web_auth` (web login authorization window), `static` (traditional allowlist), and `off` modes to protect small servers from impersonation and alt accounts
- **Embedded Lightweight Web Portal (enabled by default)**: Powered by the JDK built-in `HttpServer`, providing a player portal (`/`) and admin console (default `/admin`) for live server status, whitelist/points/shop/coupon management, and runtime feature toggles
- **Opt-in Modules with Live Toggles (disabled by default)**: Daily check-ins with streak bonuses, points shop (Web + in-game chest GUI), item/bundle coupons (with optional player binding and one-time redemption), and points/playtime leaderboards—toggleable live from `/admin` and persisted to `config.yml` without restarting
- **Offline Delivery & Full-Inventory Safety**: Web shop purchases and coupon redemptions are recorded in a SQLite pending-delivery ledger, delivered immediately when online or automatically upon next join, and safely retained if the player's inventory is full
- **Hardened Security & Concurrency**: bcrypt password hashing, isolated HttpOnly/SameSite Cookie sessions, same-origin CSRF and CSP headers, per-IP brute-force lockout, reverse-proxy anti-hijack setup guard, thread-safe status snapshots, and re-entrancy-safe delivery locking
- **Broad Server, Folia & Geyser Compatibility**: Built against Spigot `1.13.2` API and Java 8 bytecode; compatible with Bukkit, Spigot, Paper, Purpur, Leaves, and **Folia** (`1.13+`) on Java 8 / 11 / 17 / 21, with optional Geyser/Floodgate Bedrock prefix and subpath reverse-proxy support

## Choosing Between GBCServerPlugin and Gbcserver-Go

| Aspect | GBCServerPlugin (this repo, Lightweight Edition) | [Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go) (Full Server Edition) |
| --- | --- | --- |
| Deployment | Single Minecraft plugin JAR with embedded SQLite & Web | Standalone Go server + unified `GBCPlugin` |
| Best For | Single small / friends Minecraft servers wanting zero-ops setup | Medium-to-large single servers or **L2 multi-server unified consoles** |
| Core Features | Whitelist, Web portal/admin, check-in, shop (incl. in-game GUI), coupons, leaderboards | Full Web portal, check-in, shop, coupons, per-server item catalog sync |
| Advanced Ops | Lightweight; no built-in mail, alerts, or multi-server | 7-day status monitoring, SMTP mail & templates, Webhook alerts, Admin TOTP 2FA, online hot backups, public HTTPS plugin gateway |

> Use **GBCServerPlugin** if you want fast, single-JAR whitelist authorization, check-ins, shop, and coupons for a small server. Upgrade to **[Gbcserver-Go](https://github.com/zhenxun321/gbcserver-go)** if you need multi-server management, email verification, outage alerting, or a standalone high-load Web server.

## Quick Start (3 Steps)

1. **Download and install the plugin**  
   Download the latest `GBCServerPlugin-x.x.x.jar` from [GitHub Releases](https://github.com/zhenxun321/gbcserver-plugins/releases), place it into your server's `plugins/` folder, and start or restart the server.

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
| Points Shop (Web + In-Game Chest GUI) | Disabled | `config.yml` or one-click toggle in `/admin` |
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
| `/gbc shop` | Open the in-game points shop chest GUI | Shop |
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
| `/gbc admin shop add <itemId> <amount> <points> <name>` | List a new shop item (also available in `/admin`) |
| `/gbc admin coupon create <itemId> <amount> [days] [player]` | Generate a coupon code (also available in `/admin`) |

## Supported Environments & Building

- **Server**: Bukkit / Spigot / Paper / Purpur / Leaves / **Folia** (`1.13+`)
- **Java**: Java 8 / 11 / 17 / 21
- **Storage**: Automatic SQLite database at `plugins/GBCServerPlugin/gbcserver.db` (WAL mode, no external DB needed)

To build from source (requires JDK 8+ and Maven 3.6+):

```bash
mvn clean test package
```

The shaded plugin JAR is generated at `target/GBCServerPlugin-<version>.jar`.

## Help & Documentation

See the [release notes](docs/release-notes.md), [deployment & configuration guide](docs/deployment.md), [API integration guide](docs/api.md), [OpenAPI specification](openapi.yaml), and [contributing guide](CONTRIBUTING.md).

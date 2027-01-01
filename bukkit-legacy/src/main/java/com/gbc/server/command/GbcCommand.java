package com.gbc.server.command;

import com.gbc.server.GBCServerPlugin;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.gui.ShopGuiManager;
import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import com.gbc.server.storage.GbcRepository;
import com.gbc.server.storage.StorageFactory;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

/**
 * /gbc 主指令树：覆盖玩家签到、商城、个人资料、排行榜、网页密码设置以及管理员快捷管理指令。
 */
public final class GbcCommand implements CommandExecutor, TabCompleter {
    private final GBCServerPlugin plugin;
    private final GbcService service;
    private final ShopGuiManager shopGui;
    private final SchedulerCompat scheduler;

    public GbcCommand(GBCServerPlugin plugin, GbcService service, ShopGuiManager shopGui, SchedulerCompat scheduler) {
        this.plugin = plugin;
        this.service = service;
        this.shopGui = shopGui;
        this.scheduler = scheduler;
    }

    @Override
    public boolean onCommand(final CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || "help".equalsIgnoreCase(args[0])) {
            sendHelp(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "sign":
                handleSign(sender);
                return true;
            case "shop":
                handleShop(sender);
                return true;
            case "claim":
                handleClaim(sender);
                return true;
            case "profile":
            case "info":
                handleProfile(sender);
                return true;
            case "top":
            case "rank":
                handleTop(sender, args.length >= 2 ? args[1] : "points");
                return true;
            case "passwd":
            case "password":
                handleSetPassword(sender, args);
                return true;
            case "admin":
                handleAdmin(sender, args);
                return true;
            default:
                sendHelp(sender);
                return true;
        }
    }

    private void handleSign(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        final Player player = (Player) sender;
        if (!player.hasPermission("gbc.use")) {
            player.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.SignInResult result = service.signIn(player.getName());
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            if (result.success) {
                                player.sendMessage(ChatColor.GREEN + "[GBC] " + result.message
                                        + ChatColor.GRAY + " | 当前积分: " + ChatColor.GOLD + result.totalPoints);
                            } else {
                                player.sendMessage(ChatColor.YELLOW + "[GBC] " + result.message);
                            }
                        }
                    });
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "签到失败", ex);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            player.sendMessage(ChatColor.RED + "[GBC] 签到失败，请稍后重试。");
                        }
                    });
                }
            }
        });
    }

    private void handleShop(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 商城 GUI 仅限游戏内玩家打开。");
            return;
        }
        Player player = (Player) sender;
        if (!player.hasPermission("gbc.use")) {
            player.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        shopGui.openShop(player, 0);
    }

    private void handleProfile(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 请在游戏内查看个人资料。");
            return;
        }
        final Player player = (Player) sender;
        if (!player.hasPermission("gbc.use")) {
            player.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.UserProfile user = service.getUserByName(player.getName());
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            if (!player.isOnline()) {
                                return;
                            }
                            player.sendMessage(ChatColor.AQUA + "===== GBC 玩家资料 =====");
                            if (user == null) {
                                player.sendMessage(ChatColor.GRAY + "玩家: " + ChatColor.WHITE + player.getName()
                                        + ChatColor.GRAY + " (未建档)");
                                player.sendMessage(ChatColor.GRAY + "积分: " + ChatColor.GOLD + "0"
                                        + ChatColor.GRAY + " | 累计签到: " + ChatColor.GREEN + "0 天"
                                        + ChatColor.GRAY + " (连续 0 天)");
                                player.sendMessage(ChatColor.GRAY + "在线时长: " + ChatColor.WHITE + formatDuration(0L));
                                player.sendMessage(ChatColor.GRAY + "网页密码: " + ChatColor.YELLOW + "未设置（可用 /gbc passwd <密码> 设置）");
                                return;
                            }
                            player.sendMessage(ChatColor.GRAY + "玩家: " + ChatColor.WHITE + user.name
                                    + ChatColor.GRAY + " (" + user.status + ")");
                            player.sendMessage(ChatColor.GRAY + "积分: " + ChatColor.GOLD + user.points
                                    + ChatColor.GRAY + " | 累计签到: " + ChatColor.GREEN + user.totalDays + " 天"
                                    + ChatColor.GRAY + " (连续 " + user.consecutiveDays + " 天)");
                            player.sendMessage(ChatColor.GRAY + "在线时长: " + ChatColor.WHITE + formatDuration(user.onlineTimeMs));
                            player.sendMessage(ChatColor.GRAY + "网页密码: " + (user.hasPassword
                                    ? ChatColor.GREEN + "已设置"
                                    : ChatColor.YELLOW + "未设置（可用 /gbc passwd <密码> 设置）"));
                        }
                    });
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "查询玩家资料失败", ex);
                }
            }
        });
    }

    private void handleTop(final CommandSender sender, final String sortBy) {
        if (sender instanceof Player && !sender.hasPermission("gbc.use")) {
            sender.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        if (!service.getSettings().leaderboardEnabled) {
            sender.sendMessage(ChatColor.YELLOW + "[GBC] 排行榜功能当前未启用（可在 config.yml 或 Web 管理端开启）。");
            return;
        }
        final boolean byTime = "time".equalsIgnoreCase(sortBy) || "online".equalsIgnoreCase(sortBy);
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.LeaderboardEntry> entries = service.getLeaderboard(byTime ? "time" : "points", 10);
                    Runnable output = new Runnable() {
                        @Override
                        public void run() {
                            sender.sendMessage(ChatColor.AQUA + "===== GBC " + (byTime ? "在线时长" : "积分") + "排行榜 (Top 10) =====");
                            if (entries.isEmpty()) {
                                sender.sendMessage(ChatColor.GRAY + "暂无排行数据。");
                                return;
                            }
                            for (Models.LeaderboardEntry e : entries) {
                                String metric = byTime
                                        ? formatDuration(e.onlineTimeMs)
                                        : (e.points + " 积分 (签到 " + e.totalDays + " 天)");
                                sender.sendMessage(ChatColor.GOLD + "#" + e.rank + " " + ChatColor.WHITE + e.name
                                        + ChatColor.GRAY + " - " + ChatColor.GREEN + metric);
                            }
                        }
                    };
                    if (sender instanceof Player) {
                        scheduler.runPlayerTask((Player) sender, output);
                    } else {
                        scheduler.runSync(output);
                    }
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "查询排行榜失败", ex);
                }
            }
        });
    }

    private void handleClaim(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return;
        }
        Player player = (Player) sender;
        if (!player.hasPermission("gbc.use")) {
            player.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        player.sendMessage(ChatColor.AQUA + "[GBC] 正在检查并发放你的待领取物品...");
        plugin.flushPendingForPlayer(player);
    }

    private void handleSetPassword(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 请使用 /gbc admin webpass <用户名> <密码> 设置管理员网页账号。");
            return;
        }
        final Player player = (Player) sender;
        if (!player.hasPermission("gbc.use")) {
            player.sendMessage(ChatColor.RED + "[GBC] 权限不足。");
            return;
        }
        if (args.length != 2) {
            player.sendMessage(ChatColor.YELLOW + "用法: /gbc passwd <6-72位新密码>（用于登录插件内嵌 Web 门户）");
            return;
        }
        final String newPassword = args[1];
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.UserProfile existing = service.getUserByName(player.getName());
                    if (existing != null && existing.hasPassword && service.getSettings().webEnabled) {
                        scheduler.runPlayerTask(player, new Runnable() {
                            @Override
                            public void run() {
                                if (player.isOnline()) {
                                    player.sendMessage(ChatColor.YELLOW + "[GBC] 为避免明文密码写入服务端日志，已设置密码的账号请前往网页端修改密码。");
                                }
                            }
                        });
                        return;
                    }
                    service.setPlayerPassword(player.getName(), newPassword);
                    plugin.invalidatePlayerWebSessions(player.getName());
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            player.sendMessage(ChatColor.GREEN + "[GBC] 网页端登录密码已更新！");
                        }
                    });
                } catch (IllegalArgumentException ex) {
                    final String msg = ex.getMessage();
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            player.sendMessage(ChatColor.RED + "[GBC] " + msg);
                        }
                    });
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "设置玩家密码失败", ex);
                }
            }
        });
    }

    private void handleAdmin(final CommandSender sender, final String[] args) {
        if (!sender.hasPermission("gbc.admin")) {
            sender.sendMessage(ChatColor.RED + "[GBC] 需要管理员权限 (gbc.admin)。");
            return;
        }
        if (args.length < 2) {
            sendAdminHelp(sender);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "reload":
                scheduler.runAsync(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            plugin.reloadPluginConfig();
                            reply(sender, ChatColor.GREEN + "[GBC] 配置已热重载（注：database.* 与 playtime.flush-interval-seconds 需重启服务器生效）。");
                        } catch (Throwable ex) {
                            plugin.getLogger().log(Level.WARNING, "重载配置失败", ex);
                            reply(sender, ChatColor.RED + "[GBC] 重载配置失败，请检查服务端日志。");
                        }
                    }
                });
                return;
            case "webpass":
                if (args.length != 4) {
                    sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin webpass <管理员用户名> <至少8位密码>");
                    return;
                }
                if (sender instanceof Player) {
                    sender.sendMessage(ChatColor.YELLOW + "[GBC] 提示：游戏内指令参数会写入服务端日志，建议优先在控制台或网页端管理密码。");
                }
                final String adminUser = args[2];
                final String adminPass = args[3];
                scheduler.runAsync(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            service.setAdminAccount(adminUser, adminPass);
                            plugin.invalidateAdminWebSessions();
                            reply(sender, ChatColor.GREEN + "[GBC] Web 管理员账号已设置为: " + adminUser);
                        } catch (IllegalArgumentException ex) {
                            reply(sender, ChatColor.RED + "[GBC] " + ex.getMessage());
                        } catch (SQLException ex) {
                            plugin.getLogger().log(Level.WARNING, "设置 Web 管理员账号失败", ex);
                            reply(sender, ChatColor.RED + "[GBC] 保存失败，请查看控制台日志。");
                        }
                    }
                });
                return;
            case "whitelist":
                handleAdminWhitelist(sender, args);
                return;
            case "points":
                handleAdminPoints(sender, args);
                return;
            case "shop":
                handleAdminShop(sender, args);
                return;
            case "coupon":
                handleAdminCoupon(sender, args);
                return;
            case "db":
                handleAdminDb(sender, args);
                return;
            default:
                sendAdminHelp(sender);
        }
    }

    private void handleAdminDb(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin db <status|migrate> [json|sqlite]");
            return;
        }
        String op = args[2].toLowerCase(Locale.ROOT);
        if ("status".equals(op)) {
            GbcRepository repo = plugin.getRepository();
            PluginSettings s = service.getSettings();
            if (repo == null) {
                sender.sendMessage(ChatColor.RED + "[GBC] 存储后端未初始化。");
                return;
            }
            sender.sendMessage(ChatColor.AQUA + "===== GBC 存储状态 =====");
            sender.sendMessage(ChatColor.GRAY + "当前运行后端: " + ChatColor.GREEN + repo.getBackendName());
            sender.sendMessage(ChatColor.GRAY + "存储位置: " + ChatColor.WHITE + repo.getStorageLocation());
            sender.sendMessage(ChatColor.GRAY + "配置项 database.type: " + ChatColor.YELLOW + s.databaseType.configValue()
                    + (s.databaseTypeExplicit ? "" : ChatColor.GRAY + " (未显式配置)"));
            return;
        }
        if ("migrate".equals(op)) {
            if (args.length != 4) {
                sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin db migrate <json|sqlite>");
                return;
            }
            String rawTarget = args[3].trim().toLowerCase(Locale.ROOT);
            final PluginSettings.DatabaseType targetType;
            if ("json".equals(rawTarget)) {
                targetType = PluginSettings.DatabaseType.JSON;
            } else if ("sqlite".equals(rawTarget)) {
                targetType = PluginSettings.DatabaseType.SQLITE;
            } else {
                sender.sendMessage(ChatColor.RED + "[GBC] 不支持的目标后端: " + args[3] + "（仅支持 json 或 sqlite）。");
                return;
            }
            sender.sendMessage(ChatColor.AQUA + "[GBC] 正在向 " + targetType.configValue() + " 存储迁移数据，请稍候...");
            scheduler.runAsync(new Runnable() {
                @Override
                public void run() {
                    try {
                        StorageFactory.MigrationResult result = plugin.migrateDatabase(targetType);
                        reply(sender, ChatColor.GREEN + "[GBC] 数据迁移完成 (" + result.sourceBackend + " -> " + result.targetBackend + ")："
                                + "玩家 " + result.userCount
                                + "，商品 " + result.shopItemCount
                                + "，兑换码 " + result.couponCount
                                + "，待发货 " + result.pendingDeliveryCount
                                + "，管理员 " + result.adminCount + "。");
                        reply(sender, ChatColor.GRAY + "[GBC] 目标路径: " + ChatColor.WHITE + result.targetLocation);
                        reply(sender, ChatColor.YELLOW + "[GBC] 请在 config.yml 中设置 database.type: \"" + result.targetBackend + "\" 并重启服务端以生效。");
                    } catch (IllegalArgumentException ex) {
                        reply(sender, ChatColor.YELLOW + "[GBC] " + ex.getMessage());
                    } catch (SQLException ex) {
                        plugin.getLogger().log(Level.WARNING, "数据迁移失败", ex);
                        reply(sender, ChatColor.RED + "[GBC] 迁移失败: " + ex.getMessage());
                    }
                }
            });
            return;
        }
        sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin db <status|migrate> [json|sqlite]");
    }

    private void handleAdminWhitelist(final CommandSender sender, final String[] args) {
        if (args.length != 4) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin whitelist <add|ban|unban|del> <玩家名>");
            return;
        }
        final String op = args[2].toLowerCase(Locale.ROOT);
        final String target = args[3];
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok;
                    if ("add".equals(op) || "unban".equals(op)) {
                        ok = service.updateUserStatus(target, "active");
                    } else if ("ban".equals(op)) {
                        ok = service.updateUserStatus(target, "banned");
                        if (ok) {
                            plugin.invalidatePlayerWebSessions(target);
                        }
                    } else if ("del".equals(op) || "delete".equals(op)) {
                        ok = service.deleteUser(target);
                        if (ok) {
                            plugin.invalidatePlayerWebSessions(target);
                        }
                    } else {
                        reply(sender, ChatColor.YELLOW + "支持的操作: add, ban, unban, del");
                        return;
                    }
                    reply(sender, ok
                            ? ChatColor.GREEN + "[GBC] 已更新玩家 " + target + " 状态 (" + op + ")。"
                            : ChatColor.RED + "[GBC] 未找到玩家或用户名无效: " + target);
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "管理白名单失败", ex);
                    reply(sender, ChatColor.RED + "[GBC] 操作失败，请查看控制台日志。");
                }
            }
        });
    }

    private void handleAdminPoints(final CommandSender sender, final String[] args) {
        if (args.length != 5) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin points <give|set> <玩家名> <数量>");
            return;
        }
        final boolean absolute = "set".equalsIgnoreCase(args[2]);
        if (!absolute && !"give".equalsIgnoreCase(args[2])) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin points <give|set> <玩家名> <数量>");
            return;
        }
        final String target = args[3];
        final int amount;
        try {
            amount = Integer.parseInt(args[4]);
        } catch (NumberFormatException ex) {
            sender.sendMessage(ChatColor.RED + "[GBC] 数量必须为整数。");
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.UserProfile updated = service.adjustPoints(target, amount, absolute);
                    if (updated == null) {
                        reply(sender, ChatColor.RED + "[GBC] 玩家不存在: " + target);
                    } else {
                        reply(sender, ChatColor.GREEN + "[GBC] 已更新 " + updated.name + " 的积分为 " + updated.points + "。");
                    }
                } catch (SQLException ex) {
                    plugin.getLogger().log(Level.WARNING, "修改积分失败", ex);
                    reply(sender, ChatColor.RED + "[GBC] 修改失败。");
                }
            }
        });
    }

    private void handleAdminShop(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin shop add <物品ID> <数量> <积分> <商品名称>");
            return;
        }
        if ("add".equalsIgnoreCase(args[2]) && args.length >= 7) {
            final String itemId = args[3];
            if (ItemDeliveryService.resolveMaterial(itemId) == null) {
                sender.sendMessage(ChatColor.RED + "[GBC] 当前服务端无法识别物品 ID: " + itemId);
                return;
            }
            final int amount;
            final int points;
            try {
                amount = Integer.parseInt(args[4]);
                points = Integer.parseInt(args[5]);
            } catch (NumberFormatException ex) {
                sender.sendMessage(ChatColor.RED + "[GBC] 数量与积分必须为整数。");
                return;
            }
            StringBuilder nameBuilder = new StringBuilder();
            for (int i = 6; i < args.length; i++) {
                if (i > 6) {
                    nameBuilder.append(' ');
                }
                nameBuilder.append(args[i]);
            }
            final String name = nameBuilder.toString();
            scheduler.runAsync(new Runnable() {
                @Override
                public void run() {
                    try {
                        Models.ShopItem created = service.addShopItem(name, itemId, amount, points, null, "");
                        reply(sender, ChatColor.GREEN + "[GBC] 已上架商品: " + created.name
                                + " (" + created.itemId + " x" + created.amount + ", " + created.points + " 积分)");
                    } catch (Exception ex) {
                        reply(sender, ChatColor.RED + "[GBC] 上架失败: " + ex.getMessage());
                    }
                }
            });
            return;
        }
        sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin shop add <物品ID> <数量> <积分> <商品名称>");
    }

    private void handleAdminCoupon(final CommandSender sender, final String[] args) {
        if (args.length < 5 || !"create".equalsIgnoreCase(args[2])) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /gbc admin coupon create <物品ID> <数量> [有效天数=30] [指定玩家]");
            return;
        }
        final String itemId = args[3];
        if (ItemDeliveryService.resolveMaterial(itemId) == null) {
            sender.sendMessage(ChatColor.RED + "[GBC] 当前服务端无法识别物品 ID: " + itemId);
            return;
        }
        final int amount;
        final int days;
        try {
            amount = Integer.parseInt(args[4]);
            days = args.length >= 6 ? Integer.parseInt(args[5]) : 30;
        } catch (NumberFormatException ex) {
            sender.sendMessage(ChatColor.RED + "[GBC] 数量和有效天数必须为整数。");
            return;
        }
        final String designated = args.length >= 7 ? args[6] : null;
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    Models.CouponRecord coupon = service.createCoupon(
                            null,
                            Collections.singletonList(new Models.CouponReward(itemId, amount)),
                            designated,
                            days,
                            true
                    );
                    reply(sender, ChatColor.GREEN + "[GBC] 兑换码已生成: " + ChatColor.GOLD + coupon.code
                            + ChatColor.GRAY + " (" + itemId + " x" + amount + ", 有效期 " + days + " 天)");
                } catch (Exception ex) {
                    reply(sender, ChatColor.RED + "[GBC] 生成失败: " + ex.getMessage());
                }
            }
        });
    }

    private void reply(final CommandSender sender, final String message) {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                sender.sendMessage(message);
            }
        };
        if (sender instanceof Player) {
            scheduler.runPlayerTask((Player) sender, task);
        } else {
            scheduler.runSync(task);
        }
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(ChatColor.AQUA + "===== GBCServerPlugin 指令帮助 =====");
        sender.sendMessage(ChatColor.YELLOW + "/gbc sign" + ChatColor.GRAY + " - 每日签到领取积分");
        sender.sendMessage(ChatColor.YELLOW + "/gbc shop" + ChatColor.GRAY + " - 打开游戏内积分商城");
        sender.sendMessage(ChatColor.YELLOW + "/gbc claim" + ChatColor.GRAY + " - 主动领取暂存的待发物品");
        sender.sendMessage(ChatColor.YELLOW + "/gbc profile" + ChatColor.GRAY + " - 查看个人积分、签到与在线时长");
        sender.sendMessage(ChatColor.YELLOW + "/gbc top [points|time]" + ChatColor.GRAY + " - 查看积分/在线时长排行榜");
        sender.sendMessage(ChatColor.YELLOW + "/gbc passwd <密码>" + ChatColor.GRAY + " - 首次设置内嵌 Web 门户登录密码");
        sender.sendMessage(ChatColor.YELLOW + "/coupon <兑换码>" + ChatColor.GRAY + " - 兑换物品礼包");
        if (sender.hasPermission("gbc.admin")) {
            sender.sendMessage(ChatColor.GOLD + "/gbc admin" + ChatColor.GRAY + " - 查看管理员指令");
        }
    }

    private void sendAdminHelp(CommandSender sender) {
        sender.sendMessage(ChatColor.GOLD + "===== GBC 管理员指令 =====");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin reload" + ChatColor.GRAY + " - 重载 config.yml");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin webpass <用户名> <密码>" + ChatColor.GRAY + " - 设置 Web 管理员账号");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin whitelist <add|ban|unban|del> <玩家>" + ChatColor.GRAY + " - 管理白名单与封禁");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin points <give|set> <玩家> <数量>" + ChatColor.GRAY + " - 发放或设置积分");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin shop add <物品ID> <数量> <积分> <名称>" + ChatColor.GRAY + " - 上架商城物品");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin coupon create <物品ID> <数量> [天数] [指定玩家]" + ChatColor.GRAY + " - 生成兑换码");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin db status" + ChatColor.GRAY + " - 查看当前存储后端与路径");
        sender.sendMessage(ChatColor.YELLOW + "/gbc admin db migrate <json|sqlite>" + ChatColor.GRAY + " - 无损迁移数据到目标后端");
    }

    public static String formatDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        return hours + " 小时 " + mins + " 分钟";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> base = new ArrayList<>(Arrays.asList("sign", "shop", "claim", "profile", "top", "passwd", "help"));
            if (sender.hasPermission("gbc.admin")) {
                base.add("admin");
            }
            return filterPrefix(base, args[0]);
        }
        if (args.length == 2 && "top".equalsIgnoreCase(args[0])) {
            return filterPrefix(Arrays.asList("points", "time"), args[1]);
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0]) && sender.hasPermission("gbc.admin")) {
            return filterPrefix(Arrays.asList("reload", "webpass", "whitelist", "points", "shop", "coupon", "db"), args[1]);
        }
        if (args.length == 3 && "admin".equalsIgnoreCase(args[0]) && sender.hasPermission("gbc.admin")) {
            if ("whitelist".equalsIgnoreCase(args[1])) {
                return filterPrefix(Arrays.asList("add", "ban", "unban", "del"), args[2]);
            }
            if ("points".equalsIgnoreCase(args[1])) {
                return filterPrefix(Arrays.asList("give", "set"), args[2]);
            }
            if ("shop".equalsIgnoreCase(args[1])) {
                return filterPrefix(Collections.singletonList("add"), args[2]);
            }
            if ("coupon".equalsIgnoreCase(args[1])) {
                return filterPrefix(Collections.singletonList("create"), args[2]);
            }
            if ("db".equalsIgnoreCase(args[1])) {
                return filterPrefix(Arrays.asList("status", "migrate"), args[2]);
            }
        }
        if (args.length == 4 && "admin".equalsIgnoreCase(args[0])
                && "db".equalsIgnoreCase(args[1])
                && "migrate".equalsIgnoreCase(args[2])
                && sender.hasPermission("gbc.admin")) {
            return filterPrefix(Arrays.asList("json", "sqlite"), args[3]);
        }
        return Collections.emptyList();
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(c);
            }
        }
        return out;
    }
}

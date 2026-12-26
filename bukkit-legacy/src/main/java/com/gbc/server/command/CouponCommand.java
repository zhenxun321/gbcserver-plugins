package com.gbc.server.command;

import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * /coupon <兑换码> 指令实现（兼容原 GBCPlugin 使用习惯）。
 */
public final class CouponCommand implements CommandExecutor {
    private final GbcService service;
    private final ItemDeliveryService deliveryService;
    private final SchedulerCompat scheduler;
    private final Logger logger;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public CouponCommand(GbcService service, ItemDeliveryService deliveryService,
                         SchedulerCompat scheduler, Logger logger) {
        this.service = service;
        this.deliveryService = deliveryService;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("[GBC] 该指令仅限游戏内玩家执行。");
            return true;
        }
        final Player player = (Player) sender;
        if (!player.hasPermission("gbc.coupon")) {
            player.sendMessage(ChatColor.RED + "[GBC] 你没有使用兑换码的权限。");
            return true;
        }
        if (args.length != 1 || args[0].trim().isEmpty()) {
            player.sendMessage(ChatColor.YELLOW + "用法: /coupon <兑换码>");
            return true;
        }
        final String code = args[0].trim();
        final UUID playerId = player.getUniqueId();
        if (!inFlight.add(playerId)) {
            player.sendMessage(ChatColor.YELLOW + "[GBC] 正在处理上一次兑换，请稍候...");
            return true;
        }
        final Runnable releaseLock = new Runnable() {
            @Override
            public void run() {
                inFlight.remove(playerId);
            }
        };
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.RedeemResult result = service.redeemCoupon(player.getName(), code);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            inFlight.remove(playerId);
                            if (!player.isOnline()) {
                                return;
                            }
                            if (result.success) {
                                player.sendMessage(ChatColor.GREEN + "[GBC] " + result.message);
                                deliveryService.flushPendingForPlayer(player);
                            } else {
                                player.sendMessage(ChatColor.RED + "[GBC] " + result.message);
                            }
                        }
                    }, releaseLock);
                } catch (Throwable ex) {
                    inFlight.remove(playerId);
                    logger.log(Level.WARNING, "兑换码核销异常: " + player.getName(), ex);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            if (player.isOnline()) {
                                player.sendMessage(ChatColor.RED + "[GBC] 兑换服务异常，请稍后重试。");
                            }
                        }
                    });
                }
            }
        }, releaseLock);
        return true;
    }
}

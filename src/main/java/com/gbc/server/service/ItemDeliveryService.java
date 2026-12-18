package com.gbc.server.service;

import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 物品发货服务：兼容 Spigot/Paper/Folia 线程模型，支持在线即时发放与离线/故障自动补发。
 */
public final class ItemDeliveryService {
    private final GbcService service;
    private final SchedulerCompat scheduler;
    private final Logger logger;
    private final Set<UUID> deliveringPlayers = ConcurrentHashMap.newKeySet();

    public ItemDeliveryService(GbcService service, SchedulerCompat scheduler, Logger logger) {
        this.service = service;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    public static Material resolveMaterial(String rawItemId) {
        if (rawItemId == null || rawItemId.trim().isEmpty()) {
            return null;
        }
        String normalized = rawItemId.trim();
        if (normalized.toLowerCase(Locale.ROOT).startsWith("minecraft:")) {
            normalized = normalized.substring("minecraft:".length());
        }
        Material mat = Material.matchMaterial(normalized);
        if (mat == null) {
            mat = Material.matchMaterial(normalized.toUpperCase(Locale.ROOT));
        }
        if (mat == null || mat == Material.AIR) {
            return null;
        }
        return mat;
    }

    public static List<String> listServerItemIds() {
        List<String> items = new ArrayList<>();
        for (Material m : Material.values()) {
            if (m == Material.AIR || m.name().startsWith("LEGACY_")) {
                continue;
            }
            if (m.isItem()) {
                items.add("minecraft:" + m.name().toLowerCase(Locale.ROOT));
            }
        }
        return items;
    }

    /**
     * 尝试立刻为在线玩家发放其所有待领物品；若玩家不在线，则保留在数据库待下次进服发放。
     */
    public void flushPendingForPlayerName(final String playerName) {
        if (playerName == null || playerName.trim().isEmpty()) {
            return;
        }
        Player online = Bukkit.getPlayerExact(playerName.trim());
        if (online != null && online.isOnline()) {
            flushPendingForPlayer(online);
        }
    }

    public void flushPendingForPlayer(final Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        final UUID playerId = player.getUniqueId();
        final String playerName = player.getName();
        if (!deliveringPlayers.add(playerId)) {
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.PendingDelivery> pending = service.getPendingDeliveries(playerName);
                    if (pending.isEmpty()) {
                        deliveringPlayers.remove(playerId);
                        return;
                    }
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (!player.isOnline()) {
                                    return;
                                }
                                final List<Long> completedIds = new ArrayList<>();
                                for (Models.PendingDelivery delivery : pending) {
                                    if (deliverItemsSync(player, delivery)) {
                                        completedIds.add(delivery.id);
                                    }
                                }
                                if (!completedIds.isEmpty()) {
                                    scheduler.runAsync(new Runnable() {
                                        @Override
                                        public void run() {
                                            for (Long id : completedIds) {
                                                try {
                                                    service.completePendingDelivery(id);
                                                } catch (SQLException ex) {
                                                    logger.log(Level.WARNING, "核销已发货账本记录失败 id=" + id, ex);
                                                }
                                            }
                                        }
                                    });
                                }
                            } finally {
                                deliveringPlayers.remove(playerId);
                            }
                        }
                    });
                } catch (SQLException ex) {
                    deliveringPlayers.remove(playerId);
                    logger.log(Level.WARNING, "读取玩家待发货列表失败: " + playerName, ex);
                }
            }
        });
    }

    private boolean deliverItemsSync(Player player, Models.PendingDelivery delivery) {
        int maxAllowed = service.getSettings().maxItemAmount;
        List<ItemStack> stacks = new ArrayList<>();
        int totalCount = 0;

        for (Models.CouponReward reward : delivery.items) {
            Material material = resolveMaterial(reward.itemId);
            if (material == null) {
                player.sendMessage(ChatColor.RED + "[GBC] 物品 " + reward.itemId + " 无法在当前服务端识别，已保留待领取记录。");
                return false;
            }
            if (reward.amount <= 0 || totalCount + reward.amount > maxAllowed) {
                player.sendMessage(ChatColor.RED + "[GBC] 单次发货数量超限，请联系管理员检查配置。");
                return false;
            }
            int remaining = reward.amount;
            int maxStack = Math.max(1, material.getMaxStackSize());
            while (remaining > 0) {
                int part = Math.min(remaining, maxStack);
                stacks.add(new ItemStack(material, part));
                remaining -= part;
            }
            totalCount += reward.amount;
        }

        for (ItemStack stack : stacks) {
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(stack);
            for (ItemStack left : leftovers.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), left);
            }
        }
        player.saveData();
        player.sendMessage(ChatColor.GREEN + "[GBC] 已发放物品（" + delivery.sourceLabel + "）：共 "
                + delivery.items.size() + " 种，" + totalCount + " 个。");
        return true;
    }
}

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
 * 低版本 Bukkit / Spigot / Paper (1.8.8 – 1.12.2) 物品发货服务：
 * 支持 MATERIAL 与 MATERIAL:data（如 WOOL:14）格式，兼容 1.8.8 背包 API（getContents()）。
 */
public final class ItemDeliveryService {
    public static final class ParsedItem {
        public final Material material;
        public final short data;

        public ParsedItem(Material material, short data) {
            this.material = material;
            this.data = data;
        }
    }

    private final GbcService service;
    private final SchedulerCompat scheduler;
    private final Logger logger;
    private final Set<UUID> deliveringPlayers = ConcurrentHashMap.newKeySet();

    public ItemDeliveryService(GbcService service, SchedulerCompat scheduler, Logger logger) {
        this.service = service;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    public static ParsedItem parseItem(String rawItemId) {
        if (rawItemId == null || rawItemId.trim().isEmpty()) {
            return null;
        }
        String normalized = rawItemId.trim();
        if (normalized.toLowerCase(Locale.ROOT).startsWith("minecraft:")) {
            normalized = normalized.substring("minecraft:".length());
        }
        short data = 0;
        int colon = normalized.lastIndexOf(':');
        if (colon > 0) {
            String suffix = normalized.substring(colon + 1).trim();
            try {
                data = Short.parseShort(suffix);
                if (data < 0) {
                    return null;
                }
                normalized = normalized.substring(0, colon).trim();
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        Material mat = Material.matchMaterial(normalized);
        if (mat == null) {
            mat = Material.matchMaterial(normalized.toUpperCase(Locale.ROOT));
        }
        if (mat == null || mat == Material.AIR) {
            return null;
        }
        return new ParsedItem(mat, data);
    }

    public static Material resolveMaterial(String rawItemId) {
        ParsedItem parsed = parseItem(rawItemId);
        return parsed == null ? null : parsed.material;
    }

    @SuppressWarnings("deprecation")
    public static ItemStack createDisplayStack(String rawItemId, int amount) {
        ParsedItem parsed = parseItem(rawItemId);
        if (parsed == null) {
            return new ItemStack(Material.BARRIER, 1);
        }
        int qty = Math.max(1, Math.min(amount, Math.max(1, parsed.material.getMaxStackSize())));
        return parsed.data > 0 ? new ItemStack(parsed.material, qty, parsed.data) : new ItemStack(parsed.material, qty);
    }

    public static List<String> listServerItemIds() {
        List<String> items = new ArrayList<>();
        for (Material m : Material.values()) {
            if (m == null || m == Material.AIR) {
                continue;
            }
            items.add("minecraft:" + m.name().toLowerCase(Locale.ROOT));
        }
        return items;
    }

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
        final Runnable releaseLock = new Runnable() {
            @Override
            public void run() {
                deliveringPlayers.remove(playerId);
            }
        };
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
                            boolean handedOffToAsyncCleanup = false;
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
                                    handedOffToAsyncCleanup = true;
                                    try {
                                        scheduler.runAsync(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    for (Long id : completedIds) {
                                                        try {
                                                            service.completePendingDelivery(id);
                                                        } catch (SQLException ex) {
                                                            logger.log(Level.WARNING, "核销已发货账本记录失败 id=" + id, ex);
                                                        }
                                                    }
                                                } finally {
                                                    deliveringPlayers.remove(playerId);
                                                }
                                            }
                                        }, releaseLock);
                                    } catch (Throwable ex) {
                                        handedOffToAsyncCleanup = false;
                                        throw ex;
                                    }
                                }
                            } finally {
                                if (!handedOffToAsyncCleanup) {
                                    deliveringPlayers.remove(playerId);
                                }
                            }
                        }
                    }, releaseLock);
                } catch (SQLException ex) {
                    deliveringPlayers.remove(playerId);
                    logger.log(Level.WARNING, "读取玩家待发货列表失败: " + playerName, ex);
                } catch (Throwable ex) {
                    deliveringPlayers.remove(playerId);
                    logger.log(Level.WARNING, "调度玩家发货任务失败: " + playerName, ex);
                }
            }
        }, releaseLock);
    }

    @SuppressWarnings("deprecation")
    private boolean deliverItemsSync(Player player, Models.PendingDelivery delivery) {
        int maxAllowed = service.getSettings().maxItemAmount;
        List<ItemStack> stacks = new ArrayList<>();
        int totalCount = 0;

        for (Models.CouponReward reward : delivery.items) {
            ParsedItem parsed = parseItem(reward.itemId);
            if (parsed == null) {
                player.sendMessage(ChatColor.RED + "[GBC] 物品 " + reward.itemId + " 无法在当前服务端识别，已保留待领取记录。");
                return false;
            }
            if (reward.amount <= 0 || totalCount + reward.amount > maxAllowed) {
                player.sendMessage(ChatColor.RED + "[GBC] 单次发货数量超限，请联系管理员检查配置。");
                return false;
            }
            int remaining = reward.amount;
            int maxStack = Math.max(1, parsed.material.getMaxStackSize());
            while (remaining > 0) {
                int part = Math.min(remaining, maxStack);
                try {
                    ItemStack stack = parsed.data > 0
                            ? new ItemStack(parsed.material, part, parsed.data)
                            : new ItemStack(parsed.material, part);
                    stacks.add(stack);
                } catch (IllegalArgumentException ex) {
                    logger.log(Level.WARNING, "跳过无法构造 ItemStack 的异常材质: " + reward.itemId, ex);
                    player.sendMessage(ChatColor.RED + "[GBC] 物品 " + reward.itemId + " 无法作为背包物品发放，已保留待领取记录。");
                    return false;
                }
                remaining -= part;
            }
            totalCount += reward.amount;
        }

        if (!hasInventorySpace(player, stacks)) {
            player.sendMessage(ChatColor.YELLOW + "[GBC] 背包空间不足，物品（" + delivery.sourceLabel
                    + "）已安全保留在待领账本中，请清理背包后输入 /gbc claim 或重新进服领取。");
            return false;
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

    private static boolean hasInventorySpace(Player player, List<ItemStack> stacks) {
        // 1.8.8 中 PlayerInventory 没有 getStorageContents()，getContents() 返回 36 格主背包
        ItemStack[] contents = player.getInventory().getContents();
        int storageLen = Math.min(36, contents.length);
        ItemStack[] simulated = new ItemStack[storageLen];
        for (int i = 0; i < storageLen; i++) {
            simulated[i] = contents[i] == null ? null : contents[i].clone();
        }
        for (ItemStack toAdd : stacks) {
            int remaining = toAdd.getAmount();
            int maxStack = Math.max(1, toAdd.getMaxStackSize());
            for (int i = 0; i < simulated.length && remaining > 0; i++) {
                ItemStack slot = simulated[i];
                if (slot != null && slot.isSimilar(toAdd) && slot.getAmount() < maxStack) {
                    int space = maxStack - slot.getAmount();
                    int put = Math.min(space, remaining);
                    slot.setAmount(slot.getAmount() + put);
                    remaining -= put;
                }
            }
            for (int i = 0; i < simulated.length && remaining > 0; i++) {
                if (simulated[i] == null || simulated[i].getType() == Material.AIR) {
                    int put = Math.min(maxStack, remaining);
                    ItemStack placed = toAdd.clone();
                    placed.setAmount(put);
                    simulated[i] = placed;
                    remaining -= put;
                }
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }
}

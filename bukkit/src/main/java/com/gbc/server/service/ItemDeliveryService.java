package com.gbc.server.service;

import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 物品发货服务（Bukkit 1.13 – 26.4.1）：兼容 Spigot/Paper/Purpur/Leaves/Folia 线程模型，
 * 优先使用 Registry.MATERIAL（1.20.4+ / 26.x），在早期 1.13–1.20.3 自动回退 Material.matchMaterial/values。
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
        String trimmed = rawItemId.trim();
        Material mat = resolveViaRegistry(trimmed);
        if (mat == null) {
            String normalized = trimmed;
            if (normalized.toLowerCase(Locale.ROOT).startsWith("minecraft:")) {
                normalized = normalized.substring("minecraft:".length());
            }
            mat = Material.matchMaterial(normalized);
            if (mat == null) {
                mat = Material.matchMaterial(normalized.toUpperCase(Locale.ROOT));
            }
        }
        if (mat == null || mat == Material.AIR || mat.name().startsWith("LEGACY_") || !mat.isItem()) {
            return null;
        }
        return mat;
    }

    private static Material resolveViaRegistry(String rawItemId) {
        try {
            String lower = rawItemId.toLowerCase(Locale.ROOT);
            NamespacedKey key;
            int colon = lower.indexOf(':');
            if (colon > 0) {
                if ("minecraft".equals(lower.substring(0, colon))) {
                    key = NamespacedKey.minecraft(lower.substring(colon + 1));
                } else {
                    Method fromString = NamespacedKey.class.getMethod("fromString", String.class);
                    key = (NamespacedKey) fromString.invoke(null, lower);
                }
            } else {
                key = NamespacedKey.minecraft(lower);
            }
            if (key == null) {
                return null;
            }
            Class<?> registryClass = Class.forName("org.bukkit.Registry");
            Object materialRegistry = registryClass.getField("MATERIAL").get(null);
            if (materialRegistry == null) {
                return null;
            }
            Method getMethod = materialRegistry.getClass().getMethod("get", NamespacedKey.class);
            Object found = getMethod.invoke(materialRegistry, key);
            return found instanceof Material ? (Material) found : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<String> listServerItemIds() {
        List<String> items = new ArrayList<>();
        for (Material m : collectAllMaterials()) {
            if (m == null || m == Material.AIR || m.name().startsWith("LEGACY_")) {
                continue;
            }
            if (m.isItem()) {
                String id;
                try {
                    NamespacedKey key = m.getKey();
                    id = key != null ? key.toString() : ("minecraft:" + m.name().toLowerCase(Locale.ROOT));
                } catch (Throwable ignored) {
                    id = "minecraft:" + m.name().toLowerCase(Locale.ROOT);
                }
                items.add(id);
            }
        }
        return items;
    }

    @SuppressWarnings("unchecked")
    private static Iterable<Material> collectAllMaterials() {
        try {
            Class<?> registryClass = Class.forName("org.bukkit.Registry");
            Object materialRegistry = registryClass.getField("MATERIAL").get(null);
            if (materialRegistry instanceof Iterable) {
                List<Material> list = new ArrayList<>();
                for (Object obj : (Iterable<Object>) materialRegistry) {
                    if (obj instanceof Material) {
                        list.add((Material) obj);
                    }
                }
                if (!list.isEmpty()) {
                    return list;
                }
            }
        } catch (Throwable ignored) {
            // 1.13–1.20.3 回退到 Material.values()
        }
        return Arrays.asList(Material.values());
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
                try {
                    stacks.add(new ItemStack(material, part));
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
        ItemStack[] contents = player.getInventory().getStorageContents();
        ItemStack[] simulated = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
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

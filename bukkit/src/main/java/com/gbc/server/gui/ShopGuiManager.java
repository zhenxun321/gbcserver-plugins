package com.gbc.server.gui;

import com.gbc.server.model.Models;
import com.gbc.server.scheduler.SchedulerCompat;
import com.gbc.server.service.GbcService;
import com.gbc.server.service.ItemDeliveryService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 游戏内积分商城箱子 GUI（支持分页、实时库存、点击直接购买并发货）。
 */
public final class ShopGuiManager implements Listener {
    private static final int PAGE_SIZE = 45;
    private static final int PREV_SLOT = 45;
    private static final int INFO_SLOT = 49;
    private static final int NEXT_SLOT = 53;

    private final GbcService service;
    private final ItemDeliveryService deliveryService;
    private final SchedulerCompat scheduler;
    private final Logger logger;
    private final Set<UUID> purchasingPlayers = ConcurrentHashMap.newKeySet();

    public ShopGuiManager(GbcService service, ItemDeliveryService deliveryService,
                          SchedulerCompat scheduler, Logger logger) {
        this.service = service;
        this.deliveryService = deliveryService;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    public void openShop(final Player player, final int requestedPage) {
        if (!service.getSettings().shopEnabled) {
            player.sendMessage(ChatColor.RED + "[GBC] 积分商城当前已关闭。");
            return;
        }
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Models.ShopItem> items = service.listShopItems();
                    final Models.UserProfile user = service.getUserByName(player.getName());
                    final int playerPoints = user != null ? user.points : 0;
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            if (!player.isOnline()) {
                                return;
                            }
                            renderAndOpen(player, items, playerPoints, requestedPage);
                        }
                    });
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "打开积分商城失败", ex);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            player.sendMessage(ChatColor.RED + "[GBC] 加载商城失败，请稍后重试。");
                        }
                    });
                }
            }
        });
    }

    private void renderAndOpen(Player player, List<Models.ShopItem> items, int playerPoints, int requestedPage) {
        int totalPages = Math.max(1, (items.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(totalPages - 1, requestedPage));

        ShopHolder holder = new ShopHolder(page, totalPages);
        Inventory inv = Bukkit.createInventory(holder, 54,
                ChatColor.DARK_AQUA + "GBC 积分商城 " + ChatColor.GRAY + "(" + (page + 1) + "/" + totalPages + ")");
        holder.setInventory(inv);

        int start = page * PAGE_SIZE;
        int end = Math.min(items.size(), start + PAGE_SIZE);
        for (int i = start; i < end; i++) {
            Models.ShopItem item = items.get(i);
            int slot = i - start;
            holder.slotToItemId.put(slot, item.id);
            inv.setItem(slot, buildShopItemIcon(item, playerPoints));
        }

        if (page > 0) {
            inv.setItem(PREV_SLOT, buildControlIcon(Material.ARROW, ChatColor.YELLOW + "上一页", null));
        }
        List<String> infoLore = new ArrayList<>();
        infoLore.add(ChatColor.GRAY + "当前可用积分: " + ChatColor.GOLD + playerPoints);
        infoLore.add(ChatColor.GRAY + "点击上方商品即可直接购买并发放");
        inv.setItem(INFO_SLOT, buildControlIcon(Material.GOLD_INGOT, ChatColor.AQUA + "我的积分: " + playerPoints, infoLore));
        if (page + 1 < totalPages) {
            inv.setItem(NEXT_SLOT, buildControlIcon(Material.ARROW, ChatColor.YELLOW + "下一页", null));
        }

        player.openInventory(inv);
    }

    private ItemStack buildShopItemIcon(Models.ShopItem item, int playerPoints) {
        Material mat = ItemDeliveryService.resolveMaterial(item.itemId);
        if (mat == null) {
            mat = Material.BARRIER;
        }
        int displayAmount = Math.max(1, Math.min(item.amount, mat.getMaxStackSize()));
        ItemStack stack = new ItemStack(mat, displayAmount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.AQUA + item.name + ChatColor.GRAY + " x" + item.amount);
            List<String> lore = new ArrayList<>();
            if (!item.description.isEmpty()) {
                lore.add(ChatColor.WHITE + item.description);
            }
            lore.add(ChatColor.GRAY + "物品 ID: " + ChatColor.DARK_GRAY + item.itemId);
            lore.add(ChatColor.GRAY + "价格: " + ChatColor.GOLD + item.points + " 积分");
            lore.add(ChatColor.GRAY + "库存: " + (item.stock == null
                    ? ChatColor.GREEN + "无限"
                    : (item.stock > 0 ? ChatColor.GREEN + String.valueOf(item.stock) : ChatColor.RED + "已售罄")));
            lore.add("");
            if (item.stock != null && item.stock <= 0) {
                lore.add(ChatColor.RED + "✖ 已售罄");
            } else if (playerPoints >= item.points) {
                lore.add(ChatColor.GREEN + "▶ 点击立即购买");
            } else {
                lore.add(ChatColor.RED + "✖ 积分不足");
            }
            meta.setLore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildControlIcon(Material mat, String title, List<String> lore) {
        ItemStack stack = new ItemStack(mat, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(title);
            if (lore != null) {
                meta.setLore(lore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof ShopHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof ShopHolder)) {
            return;
        }
        event.setCancelled(true);
        HumanEntity clicker = event.getWhoClicked();
        if (!(clicker instanceof Player)) {
            return;
        }
        final Player player = (Player) clicker;
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= 54) {
            return;
        }
        final ShopHolder holder = (ShopHolder) event.getInventory().getHolder();
        if (rawSlot == PREV_SLOT && holder.page > 0) {
            openShop(player, holder.page - 1);
            return;
        }
        if (rawSlot == NEXT_SLOT && holder.page + 1 < holder.totalPages) {
            openShop(player, holder.page + 1);
            return;
        }
        final String shopItemId = holder.slotToItemId.get(rawSlot);
        if (shopItemId == null) {
            return;
        }
        final UUID playerId = player.getUniqueId();
        if (!purchasingPlayers.add(playerId)) {
            player.sendMessage(ChatColor.YELLOW + "[GBC] 正在处理上一笔购买，请稍候...");
            return;
        }
        final Runnable releaseLock = new Runnable() {
            @Override
            public void run() {
                purchasingPlayers.remove(playerId);
            }
        };
        scheduler.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    final Models.PurchaseResult result = service.purchaseShopItem(player.getName(), shopItemId);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            purchasingPlayers.remove(playerId);
                            if (!player.isOnline()) {
                                return;
                            }
                            if (result.success) {
                                player.sendMessage(ChatColor.GREEN + "[GBC] " + result.message
                                        + " 剩余积分: " + result.remainingPoints);
                                deliveryService.flushPendingForPlayer(player);
                                openShop(player, holder.page);
                            } else {
                                player.sendMessage(ChatColor.RED + "[GBC] " + result.message);
                            }
                        }
                    }, releaseLock);
                } catch (Throwable ex) {
                    purchasingPlayers.remove(playerId);
                    logger.log(Level.WARNING, "玩家购买商品异常: " + player.getName(), ex);
                    scheduler.runPlayerTask(player, new Runnable() {
                        @Override
                        public void run() {
                            if (player.isOnline()) {
                                player.sendMessage(ChatColor.RED + "[GBC] 购买失败，请稍后重试。");
                            }
                        }
                    });
                }
            }
        }, releaseLock);
    }

    private static final class ShopHolder implements InventoryHolder {
        final int page;
        final int totalPages;
        final Map<Integer, String> slotToItemId = new HashMap<>();
        private Inventory inventory;

        ShopHolder(int page, int totalPages) {
            this.page = page;
            this.totalPages = totalPages;
        }

        void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

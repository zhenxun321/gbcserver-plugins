package com.gbc.server.sponge7;

import com.gbc.server.model.Models;
import com.gbc.server.platform.PortablePlatform;
import com.gbc.server.platform.PortableRuntime;
import com.google.inject.Inject;
import org.slf4j.Logger;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.CommandCallable;
import org.spongepowered.api.command.CommandException;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.CommandSource;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.entity.living.player.Player;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.Order;
import org.spongepowered.api.event.game.state.GameStartedServerEvent;
import org.spongepowered.api.event.game.state.GameStoppingServerEvent;
import org.spongepowered.api.event.network.ClientConnectionEvent;
import org.spongepowered.api.item.ItemType;
import org.spongepowered.api.item.ItemTypes;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.transaction.InventoryTransactionResult;
import org.spongepowered.api.plugin.Plugin;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.text.Text;
import org.spongepowered.api.world.Location;
import org.spongepowered.api.world.World;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * GBCServerPlugin SpongeAPI 7 独立发行版（SpongeForge / SpongeVanilla，MC 1.12.2）。
 */
@Plugin(
        id = "gbcserverplugin",
        name = "GBCServerPlugin",
        version = "0.2.0",
        description = "SpongeAPI 7 (MC 1.12.2) all-in-one portable GBC server plugin.",
        authors = {"GBC_Team"}
)
public final class GBCServerSponge7Plugin implements PortablePlatform {
    private static final String PLUGIN_VERSION = "0.2.0";

    @Inject
    private Logger logger;

    @Inject
    @ConfigDir(sharedRoot = false)
    private Path configDir;

    private PortableRuntime runtime;
    private Task flushTask;

    @Listener
    public void onServerStarted(GameStartedServerEvent event) {
        this.runtime = new PortableRuntime(this, java.util.logging.Logger.getLogger("GBCServerPlugin"));
        registerCommands();
        this.runtime.start();
    }

    @Listener
    public void onServerStopping(GameStoppingServerEvent event) {
        if (runtime != null) {
            runtime.stop();
        }
    }

    private void registerCommands() {
        Sponge.getCommandManager().register(this, new RawCallable(false), "gbc", "gbcserver");
        Sponge.getCommandManager().register(this, new RawCallable(true), "coupon");
    }

    private final class RawCallable implements CommandCallable {
        private final boolean coupon;

        RawCallable(boolean coupon) {
            this.coupon = coupon;
        }

        @Override
        public CommandResult process(CommandSource source, String arguments) throws CommandException {
            String trimmed = arguments == null ? "" : arguments.trim();
            String[] args = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
            CommandActor actor = wrapActor(source);
            if (coupon) {
                runtime.handleCouponCommand(actor, args);
            } else {
                runtime.handleGbcCommand(actor, args);
            }
            return CommandResult.success();
        }

        @Override
        public List<String> getSuggestions(CommandSource source, String arguments, @Nullable Location<World> targetPosition) {
            return Collections.emptyList();
        }

        @Override
        public boolean testPermission(CommandSource source) {
            return true;
        }

        @Override
        public Optional<Text> getShortDescription(CommandSource source) {
            return Optional.of(Text.of(coupon ? "Redeem a GBC coupon code." : "GBCServerPlugin main command."));
        }

        @Override
        public Optional<Text> getHelp(CommandSource source) {
            return getShortDescription(source);
        }

        @Override
        public Text getUsage(CommandSource source) {
            return Text.of(coupon ? "/coupon <code>" : "/gbc <sign|shop|buy|claim|profile|top|passwd|admin|help>");
        }
    }

    private CommandActor wrapActor(final CommandSource source) {
        final boolean isPlayer = source instanceof Player;
        final UUID playerId = isPlayer ? ((Player) source).getUniqueId() : null;
        return new CommandActor() {
            @Override
            public boolean isPlayer() {
                return isPlayer;
            }

            @Override
            public UUID getPlayerId() {
                return playerId;
            }

            @Override
            public String getName() {
                return source.getName();
            }

            @Override
            public boolean hasPermission(String permission) {
                return !isPlayer || source.hasPermission(permission);
            }

            @Override
            public void sendMessage(String message) {
                source.sendMessage(Text.of(message));
            }
        };
    }

    @Listener(order = Order.FIRST)
    public void onAuth(ClientConnectionEvent.Auth event) {
        if (runtime == null) {
            return;
        }
        String name = event.getProfile().getName().orElse("");
        Models.WhitelistCheckResult result = runtime.checkPreLogin(name);
        if (!result.allowed) {
            event.setCancelled(true);
            event.setMessage(Text.of(result.reason));
        }
    }

    @Listener(order = Order.POST)
    public void onJoin(ClientConnectionEvent.Join event) {
        if (runtime == null) {
            return;
        }
        Player player = event.getTargetEntity();
        runtime.onPlayerJoin(player.getUniqueId(), player.getName());
    }

    @Listener(order = Order.POST)
    public void onDisconnect(ClientConnectionEvent.Disconnect event) {
        if (runtime == null) {
            return;
        }
        runtime.onPlayerQuit(event.getTargetEntity().getUniqueId());
    }

    @Override
    public Path getDataDirectory() {
        return configDir;
    }

    @Override
    public String getPluginVersion() {
        return PLUGIN_VERSION;
    }

    @Override
    public String getServerVersion() {
        return "SpongeAPI " + Sponge.getPlatform().getApi().getVersion().orElse("7")
                + " (MC " + Sponge.getPlatform().getMinecraftVersion().getName() + ")";
    }

    @Override
    public String getServerMotd() {
        return Sponge.getServer().getMotd().toPlain();
    }

    @Override
    public int getMaxPlayers() {
        return Sponge.getServer().getMaxPlayers();
    }

    @Override
    public void runAsync(Runnable task) {
        Sponge.getScheduler().createTaskBuilder().async().execute(task).submit(this);
    }

    @Override
    public void runSync(Runnable task) {
        Sponge.getScheduler().createTaskBuilder().execute(task).submit(this);
    }

    @Override
    public void scheduleSyncRepeating(Runnable task, long delaySeconds, long periodSeconds) {
        cancelScheduledTasks();
        this.flushTask = Sponge.getScheduler().createTaskBuilder()
                .delay(Math.max(1L, delaySeconds), TimeUnit.SECONDS)
                .interval(Math.max(1L, periodSeconds), TimeUnit.SECONDS)
                .execute(task)
                .submit(this);
    }

    @Override
    public void cancelScheduledTasks() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
    }

    @Override
    public boolean isPlayerOnline(UUID playerId) {
        return Sponge.getServer().getPlayer(playerId).isPresent();
    }

    @Override
    public UUID findOnlinePlayerId(String playerName) {
        Optional<Player> p = Sponge.getServer().getPlayer(playerName);
        return p.map(Player::getUniqueId).orElse(null);
    }

    @Override
    public void sendPlayerMessage(UUID playerId, String message) {
        Sponge.getServer().getPlayer(playerId).ifPresent(p -> p.sendMessage(Text.of(message)));
    }

    @Override
    public List<String> listServerItemIds() {
        List<String> items = new ArrayList<>();
        for (ItemType type : Sponge.getRegistry().getAllOf(ItemType.class)) {
            if (type == null || type == ItemTypes.NONE || type == ItemTypes.AIR) {
                continue;
            }
            items.add(type.getId());
        }
        return items;
    }

    @Override
    public boolean isValidItemId(String itemId) {
        return resolveItemType(itemId) != null;
    }

    private ItemType resolveItemType(String rawItemId) {
        if (rawItemId == null || rawItemId.trim().isEmpty()) {
            return null;
        }
        String key = rawItemId.trim().toLowerCase(Locale.ROOT);
        if (!key.contains(":")) {
            key = "minecraft:" + key;
        }
        Optional<ItemType> opt = Sponge.getRegistry().getType(ItemType.class, key);
        if (!opt.isPresent()) {
            return null;
        }
        ItemType type = opt.get();
        if (type == ItemTypes.NONE || type == ItemTypes.AIR) {
            return null;
        }
        return type;
    }

    @Override
    public boolean deliverItemsSync(UUID playerId, Models.PendingDelivery delivery, int maxAllowed) {
        Optional<Player> opt = Sponge.getServer().getPlayer(playerId);
        if (!opt.isPresent()) {
            return false;
        }
        Player player = opt.get();
        List<ItemStack> stacks = new ArrayList<>();
        int totalCount = 0;
        for (Models.CouponReward reward : delivery.items) {
            ItemType type = resolveItemType(reward.itemId);
            if (type == null) {
                player.sendMessage(Text.of("[GBC] 物品 " + reward.itemId + " 无法在当前服务端识别，已保留待领取记录。"));
                return false;
            }
            if (reward.amount <= 0 || totalCount + reward.amount > maxAllowed) {
                player.sendMessage(Text.of("[GBC] 单次发货数量超限，请联系管理员检查配置。"));
                return false;
            }
            int remaining = reward.amount;
            int maxStack = Math.max(1, type.getMaxStackQuantity());
            while (remaining > 0) {
                int part = Math.min(remaining, maxStack);
                stacks.add(ItemStack.builder().itemType(type).quantity(part).build());
                remaining -= part;
            }
            totalCount += reward.amount;
        }
        int freeSlots = 0;
        for (org.spongepowered.api.item.inventory.Inventory slot : player.getInventory().slots()) {
            if (slot.size() == 0) {
                freeSlots++;
            }
        }
        if (freeSlots < stacks.size()) {
            player.sendMessage(Text.of("[GBC] 背包空间不足，物品（" + delivery.sourceLabel
                    + "）已安全保留在待领账本中，请清理背包后输入 /gbc claim 或重新进服领取。"));
            return false;
        }
        for (ItemStack stack : stacks) {
            InventoryTransactionResult res = player.getInventory().offer(stack);
            if (res.getType() != InventoryTransactionResult.Type.SUCCESS && !res.getRejectedItems().isEmpty()) {
                player.sendMessage(Text.of("[GBC] 部分物品发放时背包已满，请清理背包。"));
            }
        }
        player.sendMessage(Text.of("[GBC] 已发放物品（" + delivery.sourceLabel + "）：共 "
                + delivery.items.size() + " 种，" + totalCount + " 个。"));
        return true;
    }

    @Override
    public void logInfo(String message) {
        logger.info(message);
    }

    @Override
    public void logWarning(String message, Throwable ex) {
        if (ex != null) {
            logger.warn(message, ex);
        } else {
            logger.warn(message);
        }
    }

    @Override
    public void logSevere(String message, Throwable ex) {
        if (ex != null) {
            logger.error(message, ex);
        } else {
            logger.error(message);
        }
    }
}

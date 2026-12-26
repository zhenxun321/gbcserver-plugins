package com.gbc.server.neoforge1211;

import com.gbc.server.model.Models;
import com.gbc.server.platform.PortablePlatform;
import com.gbc.server.platform.PortableRuntime;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.configuration.ICustomConfigurationTask;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * GBCServerPlugin NeoForge 1.21.1 独立发行版（Java 21，纯服务端模组）。
 */
@Mod("gbcserverplugin")
public final class GBCServerNeoForge1211Mod implements PortablePlatform {
    private static final String PLUGIN_VERSION = "0.2.0";
    private static final Logger LOGGER = LoggerFactory.getLogger("GBCServerPlugin");
    private static final ConfigurationTask.Type WHITELIST_TASK_TYPE =
            new ConfigurationTask.Type(ResourceLocation.fromNamespaceAndPath("gbcserverplugin", "whitelist_check"));

    private final Path configDir = FMLPaths.CONFIGDIR.get().resolve("gbcserverplugin");
    private final ExecutorService asyncExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "GBCServerPlugin-Async");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService timerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "GBCServerPlugin-Timer");
        t.setDaemon(true);
        return t;
    });

    private volatile MinecraftServer server;
    private volatile PortableRuntime runtime;
    private volatile ScheduledFuture<?> repeatingTask;

    public GBCServerNeoForge1211Mod(IEventBus modEventBus) {
        modEventBus.addListener(this::onRegisterConfigurationTasks);
        NeoForge.EVENT_BUS.register(this);
    }

    private void onRegisterConfigurationTasks(RegisterConfigurationTasksEvent event) {
        PortableRuntime current = this.runtime;
        if (current == null) {
            return;
        }
        if (!(event.getListener() instanceof ServerConfigurationPacketListenerImpl listener)) {
            return;
        }
        event.register(new ICustomConfigurationTask() {
            @Override
            public void run(Consumer<CustomPacketPayload> sender) {
                GameProfile profile = listener.getOwner();
                if (profile == null || profile.getName() == null || profile.getName().trim().isEmpty()) {
                    listener.finishCurrentTask(WHITELIST_TASK_TYPE);
                    return;
                }
                asyncExecutor.submit(() -> {
                    Models.WhitelistCheckResult result = current.checkPreLogin(profile.getName());
                    runSync(() -> {
                        if (!result.allowed) {
                            listener.disconnect(Component.literal(result.reason));
                        } else {
                            listener.finishCurrentTask(WHITELIST_TASK_TYPE);
                        }
                    });
                });
            }

            @Override
            public ConfigurationTask.Type type() {
                return WHITELIST_TASK_TYPE;
            }
        });
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        this.server = event.getServer();
        PortableRuntime nextRuntime = new PortableRuntime(this, java.util.logging.Logger.getLogger("GBCServerPlugin"));
        if (nextRuntime.start()) {
            this.runtime = nextRuntime;
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        PortableRuntime current = this.runtime;
        this.runtime = null;
        if (current != null) {
            current.stop();
        }
        cancelScheduledTasks();
        timerExecutor.shutdownNow();
        asyncExecutor.shutdownNow();
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        registerGbcCommand(dispatcher, "gbc");
        registerGbcCommand(dispatcher, "gbcserver");
        dispatcher.register(Commands.literal("coupon")
                .executes(ctx -> dispatchCommand(ctx.getSource(), true, ""))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> dispatchCommand(ctx.getSource(), true, StringArgumentType.getString(ctx, "args")))));
    }

    private void registerGbcCommand(CommandDispatcher<CommandSourceStack> dispatcher, String literal) {
        dispatcher.register(Commands.literal(literal)
                .executes(ctx -> dispatchCommand(ctx.getSource(), false, ""))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> dispatchCommand(ctx.getSource(), false, StringArgumentType.getString(ctx, "args")))));
    }

    private int dispatchCommand(CommandSourceStack source, boolean coupon, String rawArgs) {
        PortableRuntime current = this.runtime;
        if (current == null) {
            source.sendFailure(Component.literal("[GBC] 插件尚未就绪。"));
            return 0;
        }
        String trimmed = rawArgs == null ? "" : rawArgs.trim();
        String[] args = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
        CommandActor actor = wrapActor(source);
        if (coupon) {
            current.handleCouponCommand(actor, args);
        } else {
            current.handleGbcCommand(actor, args);
        }
        return 1;
    }

    private CommandActor wrapActor(final CommandSourceStack source) {
        final ServerPlayer player = source.getPlayer();
        final boolean isPlayer = player != null;
        final UUID playerId = isPlayer ? player.getUUID() : null;
        final String name = isPlayer ? player.getGameProfile().getName() : "CONSOLE";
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
                return name;
            }

            @Override
            public boolean hasPermission(String permission) {
                if (!isPlayer) {
                    return true;
                }
                if ("gbc.admin".equals(permission)) {
                    return source.hasPermission(2);
                }
                return true;
            }

            @Override
            public void sendMessage(String message) {
                if (isPlayer) {
                    sendPlayerMessage(playerId, message);
                } else {
                    source.sendSystemMessage(Component.literal(message));
                }
            }
        };
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        PortableRuntime current = this.runtime;
        if (current == null || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        current.onPlayerJoin(player.getUUID(), player.getGameProfile().getName());
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PortableRuntime current = this.runtime;
        if (current == null || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        current.onPlayerQuit(player.getUUID());
    }

    // ==================== PortablePlatform 实现 ====================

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
        MinecraftServer current = this.server;
        String mc = current != null ? current.getServerVersion() : "1.21.1";
        return "NeoForge-" + mc;
    }

    @Override
    public String getServerMotd() {
        MinecraftServer current = this.server;
        return current != null && current.getMotd() != null ? current.getMotd() : "";
    }

    @Override
    public int getMaxPlayers() {
        MinecraftServer current = this.server;
        return current != null ? current.getMaxPlayers() : 0;
    }

    @Override
    public void runAsync(Runnable task) {
        if (!asyncExecutor.isShutdown()) {
            asyncExecutor.submit(task);
        }
    }

    @Override
    public void runSync(Runnable task) {
        MinecraftServer current = this.server;
        if (current != null) {
            current.execute(task);
        }
    }

    @Override
    public void scheduleSyncRepeating(Runnable task, long delaySeconds, long periodSeconds) {
        cancelScheduledTasks();
        if (timerExecutor.isShutdown()) {
            return;
        }
        this.repeatingTask = timerExecutor.scheduleAtFixedRate(
                () -> runSync(task),
                Math.max(1L, delaySeconds),
                Math.max(1L, periodSeconds),
                TimeUnit.SECONDS
        );
    }

    @Override
    public void cancelScheduledTasks() {
        ScheduledFuture<?> current = this.repeatingTask;
        if (current != null) {
            current.cancel(false);
            this.repeatingTask = null;
        }
    }

    @Override
    public boolean isPlayerOnline(UUID playerId) {
        MinecraftServer current = this.server;
        return current != null && current.getPlayerList().getPlayer(playerId) != null;
    }

    @Override
    public UUID findOnlinePlayerId(String playerName) {
        MinecraftServer current = this.server;
        if (current == null || playerName == null || playerName.trim().isEmpty()) {
            return null;
        }
        ServerPlayer player = current.getPlayerList().getPlayerByName(playerName.trim());
        return player != null ? player.getUUID() : null;
    }

    @Override
    public void sendPlayerMessage(UUID playerId, String message) {
        MinecraftServer current = this.server;
        if (current == null || playerId == null) {
            return;
        }
        ServerPlayer player = current.getPlayerList().getPlayer(playerId);
        if (player != null) {
            player.sendSystemMessage(Component.literal(message));
        }
    }

    @Override
    public List<String> listServerItemIds() {
        Set<String> items = new LinkedHashSet<>();
        for (Map.Entry<ResourceKey<Item>, Item> entry : BuiltInRegistries.ITEM.entrySet()) {
            if (entry.getValue() != null && entry.getValue() != Items.AIR) {
                items.add(entry.getKey().location().toString().toLowerCase(Locale.ROOT));
            }
        }
        return new ArrayList<>(items);
    }

    @Override
    public boolean isValidItemId(String itemId) {
        return resolveItem(itemId) != null;
    }

    private Item resolveItem(String rawItemId) {
        if (rawItemId == null || rawItemId.trim().isEmpty()) {
            return null;
        }
        String normalized = rawItemId.trim().toLowerCase(Locale.ROOT);
        if (!normalized.contains(":")) {
            normalized = "minecraft:" + normalized;
        }
        ResourceLocation loc = ResourceLocation.tryParse(normalized);
        if (loc == null) {
            return null;
        }
        Optional<Item> optItem = BuiltInRegistries.ITEM.getOptional(loc);
        if (!optItem.isPresent() || optItem.get() == Items.AIR) {
            return null;
        }
        return optItem.get();
    }

    @Override
    public boolean deliverItemsSync(UUID playerId, Models.PendingDelivery delivery, int maxAllowed) {
        MinecraftServer current = this.server;
        if (current == null || playerId == null) {
            return false;
        }
        ServerPlayer player = current.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return false;
        }
        List<ItemStack> stacks = new ArrayList<>();
        int totalCount = 0;
        for (Models.CouponReward reward : delivery.items) {
            Item item = resolveItem(reward.itemId);
            if (item == null) {
                player.sendSystemMessage(Component.literal("[GBC] 物品 " + reward.itemId + " 无法在当前服务端识别，已保留待领取记录。"));
                return false;
            }
            if (reward.amount <= 0 || totalCount + reward.amount > maxAllowed) {
                player.sendSystemMessage(Component.literal("[GBC] 单次发货数量超限，请联系管理员检查配置。"));
                return false;
            }
            int remaining = reward.amount;
            int maxStack = Math.max(1, item.getDefaultMaxStackSize());
            while (remaining > 0) {
                int part = Math.min(remaining, maxStack);
                stacks.add(new ItemStack(item, part));
                remaining -= part;
            }
            totalCount += reward.amount;
        }
        int freeSlots = 0;
        for (ItemStack slotStack : player.getInventory().items) {
            if (slotStack.isEmpty()) {
                freeSlots++;
            }
        }
        if (freeSlots < stacks.size()) {
            player.sendSystemMessage(Component.literal("[GBC] 背包空间不足，物品（" + delivery.sourceLabel
                    + "）已安全保留在待领账本中，请清理背包后输入 /gbc claim 或重新进服领取。"));
            return false;
        }
        for (ItemStack stack : stacks) {
            player.getInventory().add(stack);
        }
        player.inventoryMenu.broadcastChanges();
        player.sendSystemMessage(Component.literal("[GBC] 已发放物品（" + delivery.sourceLabel + "）：共 "
                + delivery.items.size() + " 种，" + totalCount + " 个。"));
        return true;
    }

    @Override
    public void logInfo(String message) {
        LOGGER.info(message);
    }

    @Override
    public void logWarning(String message, Throwable ex) {
        if (ex != null) {
            LOGGER.warn(message, ex);
        } else {
            LOGGER.warn(message);
        }
    }

    @Override
    public void logSevere(String message, Throwable ex) {
        if (ex != null) {
            LOGGER.error(message, ex);
        } else {
            LOGGER.error(message);
        }
    }
}

package com.gbc.server.sponge14;

import com.gbc.server.model.Models;
import com.gbc.server.platform.PortablePlatform;
import com.gbc.server.platform.PortableRuntime;
import com.google.inject.Inject;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.apache.logging.log4j.Logger;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.command.CommandCompletion;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.parameter.ArgumentReader;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.Order;
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent;
import org.spongepowered.api.event.lifecycle.StartedEngineEvent;
import org.spongepowered.api.event.lifecycle.StoppingEngineEvent;
import org.spongepowered.api.event.network.ServerSideConnectionEvent;
import org.spongepowered.api.item.ItemType;
import org.spongepowered.api.item.ItemTypes;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.registry.Registry;
import org.spongepowered.api.registry.RegistryTypes;
import org.spongepowered.api.scheduler.ScheduledTask;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.plugin.builtin.jvm.Plugin;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * GBCServerPlugin SpongeAPI 14 独立发行版（SpongeForge / SpongeNeo / SpongeVanilla，MC 1.21.4，Java 21）。
 */
@Plugin("gbcserverplugin")
public final class GBCServerSponge14Plugin implements PortablePlatform {
    private static final String PLUGIN_VERSION = "0.2.0";

    private final PluginContainer container;
    private final Logger logger;
    private final Path configDir;

    private PortableRuntime runtime;
    private ScheduledTask flushTask;

    @Inject
    public GBCServerSponge14Plugin(
            PluginContainer container,
            Logger logger,
            @ConfigDir(sharedRoot = false) Path configDir
    ) {
        this.container = container;
        this.logger = logger;
        this.configDir = configDir;
    }

    @Listener
    public void onServerStarted(StartedEngineEvent<Server> event) {
        this.runtime = new PortableRuntime(this, java.util.logging.Logger.getLogger("GBCServerPlugin"));
        this.runtime.start();
    }

    @Listener
    public void onServerStopping(StoppingEngineEvent<Server> event) {
        if (runtime != null) {
            runtime.stop();
        }
    }

    @Listener
    public void onRegisterCommands(RegisterCommandEvent<Command.Raw> event) {
        event.register(container, new RawAdapter(false), "gbc", "gbcserver");
        event.register(container, new RawAdapter(true), "coupon");
    }

    private final class RawAdapter implements Command.Raw {
        private final boolean coupon;

        RawAdapter(boolean coupon) {
            this.coupon = coupon;
        }

        @Override
        public CommandResult process(CommandCause cause, ArgumentReader.Mutable arguments) {
            if (runtime == null) {
                cause.audience().sendMessage(Component.text("[GBC] 插件尚未就绪。"));
                return CommandResult.success();
            }
            String raw = arguments.remaining().trim();
            String[] args = raw.isEmpty() ? new String[0] : raw.split("\\s+");
            CommandActor actor = wrapActor(cause);
            if (coupon) {
                runtime.handleCouponCommand(actor, args);
            } else {
                runtime.handleGbcCommand(actor, args);
            }
            return CommandResult.success();
        }

        @Override
        public List<CommandCompletion> complete(CommandCause cause, ArgumentReader.Mutable arguments) {
            return Collections.emptyList();
        }

        @Override
        public boolean canExecute(CommandCause cause) {
            return true;
        }

        @Override
        public Optional<Component> shortDescription(CommandCause cause) {
            return Optional.of(Component.text(coupon ? "Redeem a GBC coupon code." : "GBCServerPlugin main command."));
        }

        @Override
        public Optional<Component> extendedDescription(CommandCause cause) {
            return shortDescription(cause);
        }

        @Override
        public Component usage(CommandCause cause) {
            return Component.text(coupon ? "/coupon <code>" : "/gbc <sign|shop|buy|claim|profile|top|passwd|admin|help>");
        }
    }

    private CommandActor wrapActor(final CommandCause cause) {
        final Optional<ServerPlayer> playerOpt = cause.first(ServerPlayer.class);
        final boolean isPlayer = playerOpt.isPresent();
        final UUID playerId = isPlayer ? playerOpt.get().uniqueId() : null;
        final String name = isPlayer ? playerOpt.get().name() : "CONSOLE";
        final Audience audience = cause.audience();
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
                return !isPlayer || cause.hasPermission(permission);
            }

            @Override
            public void sendMessage(String message) {
                audience.sendMessage(Component.text(message));
            }
        };
    }

    @Listener(order = Order.FIRST)
    public void onAuth(ServerSideConnectionEvent.Auth event) {
        if (runtime == null) {
            return;
        }
        String name = event.profile().name().orElse("");
        Models.WhitelistCheckResult result = runtime.checkPreLogin(name);
        if (!result.allowed) {
            event.setCancelled(true);
            event.setMessage(Component.text(result.reason));
        }
    }

    @Listener(order = Order.POST)
    public void onJoin(ServerSideConnectionEvent.Join event) {
        if (runtime == null) {
            return;
        }
        ServerPlayer player = event.player();
        runtime.onPlayerJoin(player.uniqueId(), player.name());
    }

    @Listener(order = Order.POST)
    public void onLeave(ServerSideConnectionEvent.Leave event) {
        if (runtime == null) {
            return;
        }
        runtime.onPlayerQuit(event.player().uniqueId());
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
        return "SpongeAPI " + Sponge.platform().container(org.spongepowered.api.Platform.Component.API).metadata().version()
                + " (MC " + Sponge.platform().minecraftVersion().name() + ")";
    }

    @Override
    public String getServerMotd() {
        return PlainTextComponentSerializer.plainText().serialize(Sponge.server().motd());
    }

    @Override
    public int getMaxPlayers() {
        return Sponge.server().maxPlayers();
    }

    @Override
    public void runAsync(Runnable task) {
        Sponge.asyncScheduler().submit(Task.builder().plugin(container).execute(task).build());
    }

    @Override
    public void runSync(Runnable task) {
        Sponge.server().scheduler().submit(Task.builder().plugin(container).execute(task).build());
    }

    @Override
    public void scheduleSyncRepeating(Runnable task, long delaySeconds, long periodSeconds) {
        cancelScheduledTasks();
        this.flushTask = Sponge.server().scheduler().submit(
                Task.builder()
                        .plugin(container)
                        .delay(Math.max(1L, delaySeconds), TimeUnit.SECONDS)
                        .interval(Math.max(1L, periodSeconds), TimeUnit.SECONDS)
                        .execute(task)
                        .build()
        );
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
        return Sponge.server().player(playerId).isPresent();
    }

    @Override
    public UUID findOnlinePlayerId(String playerName) {
        Optional<ServerPlayer> p = Sponge.server().player(playerName);
        return p.map(ServerPlayer::uniqueId).orElse(null);
    }

    @Override
    public void sendPlayerMessage(UUID playerId, String message) {
        Sponge.server().player(playerId).ifPresent(p -> p.sendMessage(Component.text(message)));
    }

    @Override
    public List<String> listServerItemIds() {
        List<String> items = new ArrayList<>();
        Registry<ItemType> registry = Sponge.game().registry(RegistryTypes.ITEM_TYPE);
        registry.streamEntries().forEach(entry -> {
            ItemType type = entry.value();
            if (type != null && !type.equals(ItemTypes.AIR.get())) {
                items.add(entry.key().asString());
            }
        });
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
        String keyStr = rawItemId.trim().toLowerCase(Locale.ROOT);
        if (!keyStr.contains(":")) {
            keyStr = "minecraft:" + keyStr;
        }
        ResourceKey key;
        try {
            key = ResourceKey.resolve(keyStr);
        } catch (Throwable ignored) {
            return null;
        }
        Optional<ItemType> opt = Sponge.game().registry(RegistryTypes.ITEM_TYPE).findValue(key);
        if (!opt.isPresent() || opt.get().equals(ItemTypes.AIR.get())) {
            return null;
        }
        return opt.get();
    }

    @Override
    public boolean deliverItemsSync(UUID playerId, Models.PendingDelivery delivery, int maxAllowed) {
        Optional<ServerPlayer> opt = Sponge.server().player(playerId);
        if (!opt.isPresent()) {
            return false;
        }
        ServerPlayer player = opt.get();
        List<ItemStack> stacks = new ArrayList<>();
        int totalCount = 0;
        for (Models.CouponReward reward : delivery.items) {
            ItemType type = resolveItemType(reward.itemId);
            if (type == null) {
                player.sendMessage(Component.text("[GBC] 物品 " + reward.itemId + " 无法在当前服务端识别，已保留待领取记录。"));
                return false;
            }
            if (reward.amount <= 0 || totalCount + reward.amount > maxAllowed) {
                player.sendMessage(Component.text("[GBC] 单次发货数量超限，请联系管理员检查配置。"));
                return false;
            }
            int remaining = reward.amount;
            int maxStack = Math.max(1, type.maxStackQuantity());
            while (remaining > 0) {
                int part = Math.min(remaining, maxStack);
                stacks.add(ItemStack.of(type, part));
                remaining -= part;
            }
            totalCount += reward.amount;
        }
        int freeSlots = 0;
        for (Slot slot : player.inventory().primary().slots()) {
            if (slot.peek().isEmpty()) {
                freeSlots++;
            }
        }
        if (freeSlots < stacks.size()) {
            player.sendMessage(Component.text("[GBC] 背包空间不足，物品（" + delivery.sourceLabel
                    + "）已安全保留在待领账本中，请清理背包后输入 /gbc claim 或重新进服领取。"));
            return false;
        }
        for (ItemStack stack : stacks) {
            player.inventory().primary().offer(stack);
        }
        player.sendMessage(Component.text("[GBC] 已发放物品（" + delivery.sourceLabel + "）：共 "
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

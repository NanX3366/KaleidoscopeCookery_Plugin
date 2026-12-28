package net.kaleidoscope.cookery.block.entity;

import com.mojang.datafixers.util.Pair;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kaleidoscope.lib.compat.NmsCompat;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.plugin.network.BukkitNetworkManager;
import net.momirealms.craftengine.bukkit.util.ItemStackUtils;
import net.momirealms.craftengine.core.entity.player.Player;
import net.momirealms.craftengine.core.util.VersionHelper;
import net.momirealms.craftengine.proxy.minecraft.network.protocol.game.ClientboundContainerSetContentPacketProxy;
import net.momirealms.craftengine.proxy.minecraft.network.protocol.game.ClientboundContainerSetSlotPacketProxy;
import net.momirealms.craftengine.proxy.minecraft.network.protocol.game.ClientboundSetEquipmentPacketProxy;
import net.momirealms.craftengine.proxy.minecraft.world.entity.EquipmentSlotProxy;
import net.momirealms.craftengine.proxy.minecraft.world.entity.PositionMoveRotationProxy;
import net.momirealms.craftengine.proxy.minecraft.world.phys.Vec3Proxy;
import org.bukkit.inventory.ItemStack;

/**
 * Netty pipeline handlers and packet helpers for fake pumpkin helmet overlay and
 * spectator teleport interception while a player is hiding inside a trash can.
 */
final class TrashCanPacketInterceptor {
    private static final System.Logger LOGGER = System.getLogger(TrashCanPacketInterceptor.class.getName());
    private static final AtomicBoolean REWRITE_WARNED = new AtomicBoolean();

    private static final int PLAYER_INVENTORY_CONTAINER_ID = 0;
    private static final int HELMET_SLOT = 5;
    private static final String HELMET_REWRITER = "kaleidoscopecookery_trashcan_helmet";
    private static final String TELEPORT_BLOCKER = "kaleidoscopecookery_trashcan_spectate";
    private static final System.Logger POSITION_LOGGER =
            System.getLogger(TrashCanPacketInterceptor.class.getName() + ".position");

    // 位置包固定 id=-1：服务端 awaitingTeleport 恒为非负整数，客户端回传的确认包会被直接忽略（183: return）
    // 同时服务端自身未进入 awaitingPositionFromClient 状态，不会因此卡住玩家后续正常移动包处理
    private static volatile Constructor<?> positionPacketConstructor;
    private static volatile boolean positionConstructorModern;
    private static volatile Object rotationRelatives;

    private TrashCanPacketInterceptor() { }

    /**
     * 仅拉回玩家坐标、保持玩家当前 yaw/pitch 不变的位置同步包（不触发 Bukkit PlayerTeleportEvent）。
     * 1.21.1 使用 (int, double x3, float x2, Set, [boolean])，1.21.2+ 使用 (int, PositionMoveRotation, Set, [boolean])。
     */
    static void sendPositionPin(org.bukkit.entity.Player player, double x, double y, double z) {
        try {
            Constructor<?> ctor = ensurePositionPacketBinding();
            Object packet;
            if (positionConstructorModern) {
                Object pmr = PositionMoveRotationProxy.INSTANCE.newInstance(
                        Vec3Proxy.INSTANCE.newInstance(x, y, z), Vec3Proxy.ZERO, 0f, 0f);
                Object[] args = ctor.getParameterCount() == 4
                        ? new Object[] { -1, pmr, rotationRelatives, false }
                        : new Object[] { -1, pmr, rotationRelatives };
                packet = ctor.newInstance(args);
            } else {
                Object[] args = ctor.getParameterCount() == 8
                        ? new Object[] { -1, x, y, z, 0f, 0f, rotationRelatives, false }
                        : new Object[] { -1, x, y, z, 0f, 0f, rotationRelatives };
                packet = ctor.newInstance(args);
            }
            BukkitAdaptor.adapt(player).sendPacket(packet, false);
        } catch (Throwable error) {
            POSITION_LOGGER.log(System.Logger.Level.WARNING, "Failed to send trash can position pin packet", error);
        }
    }

    private static Constructor<?> ensurePositionPacketBinding() throws ReflectiveOperationException {
        Constructor<?> cached = positionPacketConstructor;
        if (cached != null) {
            return cached;
        }
        synchronized (TrashCanPacketInterceptor.class) {
            if (positionPacketConstructor != null) {
                return positionPacketConstructor;
            }
            boolean modern = VersionHelper.isOrAbove1_21_2;
            Class<?> packetClass = Class.forName("net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket");
            Class<?> relEnum = findClass("net.minecraft.world.entity.Relative");
            if (relEnum == null) {
                relEnum = Class.forName("net.minecraft.world.entity.RelativeMovement");
            }
            Object yRotRel = relEnum.getField("Y_ROT").get(null);
            Object xRotRel = relEnum.getField("X_ROT").get(null);
            Set<Object> relSet = Set.of(yRotRel, xRotRel);

            Constructor<?> found = null;
            for (Constructor<?> c : packetClass.getConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length < 3 || p[0] != int.class) continue;
                if (modern && (p.length == 3 || p.length == 4) && p[2] == Set.class
                        && p[1].getName().equals("net.minecraft.world.entity.PositionMoveRotation")) {
                    found = c;
                    break;
                }
                if (!modern && (p.length == 7 || p.length == 8) && p[1] == double.class && p[6] == Set.class) {
                    found = c;
                    break;
                }
            }
            if (found == null) {
                throw new NoSuchMethodException("ClientboundPlayerPositionPacket compatible constructor not found");
            }
            positionConstructorModern = modern;
            rotationRelatives = relSet;
            positionPacketConstructor = found;
            return found;
        }
    }

    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    static void sendFakeHelmet(org.bukkit.entity.Player player, ItemStack helmet) {
        Object nmsHelmet = ItemStackUtils.unwrap(helmet);
        Player cePlayer = BukkitAdaptor.adapt(player);
        cePlayer.sendPacket(ClientboundContainerSetSlotPacketProxy.INSTANCE.newInstance(
                PLAYER_INVENTORY_CONTAINER_ID, 0, HELMET_SLOT, nmsHelmet), false);
        cePlayer.sendPacket(ClientboundSetEquipmentPacketProxy.INSTANCE.newInstance(
                player.getEntityId(), List.of(new Pair<>(EquipmentSlotProxy.HEAD, nmsHelmet))), false);
    }

    static void clearFakeHelmet(org.bukkit.entity.Player player) {
        sendFakeHelmet(player, player.getInventory().getHelmet());
    }

    static void addTeleportBlocker(org.bukkit.entity.Player player) {
        Channel channel = BukkitNetworkManager.instance().getChannel(player);
        if (channel == null) {
            return;
        }
        runOnChannel(channel, () -> {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(TELEPORT_BLOCKER) != null || pipeline.get("packet_handler") == null) {
                return;
            }
            pipeline.addBefore("packet_handler", TELEPORT_BLOCKER, new SpectateTeleportBlocker());
        });
    }

    static void removeTeleportBlocker(org.bukkit.entity.Player player) {
        Channel channel = BukkitNetworkManager.instance().getChannel(player);
        if (channel == null) {
            return;
        }
        runOnChannel(channel, () -> {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(TELEPORT_BLOCKER) != null) {
                pipeline.remove(TELEPORT_BLOCKER);
            }
        });
    }

    static void addHelmetRewriter(org.bukkit.entity.Player player, ItemStack helmet) {
        Channel channel = BukkitNetworkManager.instance().getChannel(player);
        if (channel == null) {
            return;
        }
        int entityId = player.getEntityId();
        Object fakeHelmet = ItemStackUtils.unwrap(helmet);
        runOnChannel(channel, () -> {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(HELMET_REWRITER) != null || pipeline.get("packet_handler") == null) {
                return;
            }
            pipeline.addBefore("packet_handler", HELMET_REWRITER, new FakeHelmetRewriter(entityId, fakeHelmet));
        });
    }

    static void removeHelmetRewriter(org.bukkit.entity.Player player) {
        Channel channel = BukkitNetworkManager.instance().getChannel(player);
        if (channel == null) {
            return;
        }
        runOnChannel(channel, () -> {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(HELMET_REWRITER) != null) {
                pipeline.remove(HELMET_REWRITER);
            }
        });
    }

    private static void runOnChannel(Channel channel, Runnable task) {
        if (channel.eventLoop().inEventLoop()) {
            task.run();
        } else {
            channel.eventLoop().execute(task);
        }
    }

    private static final class FakeHelmetRewriter extends ChannelOutboundHandlerAdapter {
        private final int playerEntityId;
        private final Object fakeHelmet;

        private FakeHelmetRewriter(int playerEntityId, Object fakeHelmet) {
            this.playerEntityId = playerEntityId;
            this.fakeHelmet = fakeHelmet;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            Object rewritten;
            try {
                rewritten = rewrite(msg);
            } catch (RuntimeException error) {
                if (REWRITE_WARNED.compareAndSet(false, true)) {
                    LOGGER.log(System.Logger.Level.WARNING,
                            "Failed to rewrite trash can helmet overlay packet (" + msg.getClass().getSimpleName() + ")",
                            error);
                }
                rewritten = msg;
            }
            super.write(ctx, rewritten, promise);
        }

        private Object rewrite(Object msg) {
            if (ClientboundContainerSetSlotPacketProxy.CLASS.isInstance(msg)) {
                return rewriteSlot(msg);
            }
            if (ClientboundContainerSetContentPacketProxy.CLASS.isInstance(msg)) {
                return rewriteContent(msg);
            }
            if (ClientboundSetEquipmentPacketProxy.CLASS.isInstance(msg)) {
                return rewriteEquipment(msg);
            }
            return msg;
        }

        private Object rewriteContent(Object msg) {
            ClientboundContainerSetContentPacketProxy proxy = ClientboundContainerSetContentPacketProxy.INSTANCE;
            int container = proxy.getContainerId(msg);
            List<Object> items = proxy.getItems(msg);
            if (container != PLAYER_INVENTORY_CONTAINER_ID || items.size() <= HELMET_SLOT) {
                return msg;
            }
            List<Object> copy = new ArrayList<>(items);
            copy.set(HELMET_SLOT, this.fakeHelmet);
            return proxy.newInstance(container, proxy.getStateId(msg), copy, proxy.getCarriedItem(msg));
        }

        private Object rewriteSlot(Object msg) {
            ClientboundContainerSetSlotPacketProxy proxy = ClientboundContainerSetSlotPacketProxy.INSTANCE;
            int container = proxy.getContainerId(msg);
            int slot = proxy.getSlot(msg);
            if (container != PLAYER_INVENTORY_CONTAINER_ID || slot != HELMET_SLOT) {
                return msg;
            }
            return proxy.newInstance(PLAYER_INVENTORY_CONTAINER_ID, proxy.getStateId(msg), HELMET_SLOT, this.fakeHelmet);
        }

        private Object rewriteEquipment(Object msg) {
            ClientboundSetEquipmentPacketProxy proxy = ClientboundSetEquipmentPacketProxy.INSTANCE;
            if (proxy.getEntityId(msg) != this.playerEntityId) {
                return msg;
            }
            List<Pair<Object, Object>> slots = new ArrayList<>(proxy.getSlots(msg));
            boolean changed = false;
            for (int i = 0; i < slots.size(); i++) {
                if (slots.get(i).getFirst() == EquipmentSlotProxy.HEAD) {
                    slots.set(i, new Pair<>(EquipmentSlotProxy.HEAD, this.fakeHelmet));
                    changed = true;
                }
            }
            return changed ? proxy.newInstance(this.playerEntityId, slots) : msg;
        }
    }

    private static final class SpectateTeleportBlocker extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (NmsCompat.isSpectatePacket(msg)) {
                return;
            }
            super.channelRead(ctx, msg);
        }
    }
}

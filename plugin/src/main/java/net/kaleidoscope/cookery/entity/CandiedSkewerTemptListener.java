package net.kaleidoscope.cookery.entity;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;

/**
 * 裹糖果串吸引动物（对齐原模组 EntityJoinWorldEvent 与参考仓库 SkewerTemptGoal）：
 * 裹糖苹果串/裹糖发光浆果串 -> 蜜蜂，裹糖甜浆果串 -> 狐狸，
 * 裹糖紫颂果串 -> 末影人，裹糖猪儿虫串 -> 鸡。
 * Paper 自定义 Goal 不持久化，实体每次进入世界时按类型重新注入。
 */
public final class CandiedSkewerTemptListener implements Listener {

    private static final int PRIORITY = 3;
    private static final Map<Key, EntityType> LURES = new HashMap<>();

    static {
        LURES.put(Key.of("kaleidoscopecookery:candied_apple_skewer"), EntityType.BEE);
        LURES.put(Key.of("kaleidoscopecookery:candied_glow_berry_skewer"), EntityType.BEE);
        LURES.put(Key.of("kaleidoscopecookery:candied_sweet_berry_skewer"), EntityType.FOX);
        LURES.put(Key.of("kaleidoscopecookery:candied_chorus_fruit_skewer"), EntityType.ENDERMAN);
        LURES.put(Key.of("kaleidoscopecookery:candied_caterpillar_skewer"), EntityType.CHICKEN);
    }

    private static final GoalKey<Mob> KEY = GoalKey.of(Mob.class,
            new NamespacedKey("kaleidoscopecookeryplugin", "follow_candied_skewer"));

    @EventHandler
    public void onEntityAdd(EntityAddToWorldEvent event) {
        if (!(event.getEntity() instanceof Mob mob)) {
            return;
        }
        switch (mob.getType()) {
            case BEE, CHICKEN, FOX, ENDERMAN -> {
                if (!Bukkit.getMobGoals().hasGoal(mob, KEY)) {
                    Bukkit.getMobGoals().addGoal(mob, PRIORITY, new SkewerTemptGoal(mob));
                }
            }
            default -> { }
        }
    }

    private static final class SkewerTemptGoal implements Goal<Mob> {
        private static final int RANGE = 10;
        private static final double RANGE_SQ = RANGE * RANGE;
        private static final double ARRIVE_DIST_SQ = 2.5 * 2.5;

        private final Mob mob;
        private Player target;
        private int searchCooldown;
        private int pathCooldown;

        private SkewerTemptGoal(Mob mob) {
            this.mob = mob;
        }

        @Override
        public GoalKey<Mob> getKey() {
            return KEY;
        }

        @Override
        public EnumSet<GoalType> getTypes() {
            return EnumSet.of(GoalType.MOVE, GoalType.LOOK);
        }

        @Override
        public boolean shouldActivate() {
            if (mob.isDead() || !mob.isValid() || mob.getTarget() != null) {
                return false;
            }
            if (searchCooldown-- > 0) {
                return false;
            }
            searchCooldown = 10;
            Location origin = mob.getLocation();
            double nearest = RANGE_SQ;
            Player best = null;
            for (Player player : mob.getWorld().getNearbyPlayers(origin, RANGE)) {
                if (!isLuring(player)) {
                    continue;
                }
                double distance = player.getLocation().distanceSquared(origin);
                if (distance <= nearest) {
                    best = player;
                    nearest = distance;
                }
            }
            target = best;
            return target != null;
        }

        @Override
        public boolean shouldStayActive() {
            return target != null && isLuring(target) && mob.getTarget() == null
                    && mob.getLocation().distanceSquared(target.getLocation()) <= RANGE_SQ;
        }

        private boolean isLuring(Player player) {
            if (!Bukkit.isOwnedByCurrentRegion(player) || !player.isValid() || player.isDead()
                    || player.getWorld() != mob.getWorld() || player.getGameMode() == GameMode.SPECTATOR) {
                return false;
            }
            return matches(player.getInventory().getItemInMainHand()) || matches(player.getInventory().getItemInOffHand());
        }

        private boolean matches(ItemStack held) {
            if (held == null || held.getType().isAir()) {
                return false;
            }
            Key itemId = CraftEngineItems.getCustomItemId(held);
            return itemId != null && LURES.get(itemId) == mob.getType();
        }

        @Override
        public void start() {
            pathCooldown = 0;
        }

        @Override
        public void tick() {
            if (target == null || !Bukkit.isOwnedByCurrentRegion(target)
                    || !target.isValid() || target.getWorld() != mob.getWorld()) {
                return;
            }
            mob.lookAt(target);
            if (pathCooldown-- > 0) {
                return;
            }
            pathCooldown = 5;
            if (mob.getLocation().distanceSquared(target.getLocation()) < ARRIVE_DIST_SQ) {
                mob.getPathfinder().stopPathfinding();
            } else {
                mob.getPathfinder().moveTo(target, mob.getType() == EntityType.BEE ? 1.25 : 1.0);
            }
        }

        @Override
        public void stop() {
            target = null;
            mob.getPathfinder().stopPathfinding();
        }
    }
}

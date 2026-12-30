package net.kaleidoscope.cookery.item.listener;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kaleidoscope.lib.scheduler.SafeScheduler;
import net.momirealms.craftengine.bukkit.item.BukkitItemManager;
import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.core.util.ItemUtils;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * 农夫套装水中加速（对齐原模组 ArmorEffectEvent）：
 * 玩家在水中且 4 个护甲槽全部穿齐 草帽/缀花草帽 + 农夫围裙 + 农夫长裤 + 农夫皮靴 时，
 * 每 20 tick 补一次 25 tick 的海豚的恩惠（DOLPHINS_GRACE），离开水后最多 1.25 秒内自然消退。
 */
public final class FarmerArmorEffectListener implements Listener {
    private static final Key FARMER_CHEST = Key.of("kaleidoscopecookery:farmer_chest_plate");
    private static final Key FARMER_LEGS = Key.of("kaleidoscopecookery:farmer_leggings");
    private static final Key FARMER_BOOTS = Key.of("kaleidoscopecookery:farmer_boots");
    private static final Set<Key> STRAW_HATS = Set.of(
            Key.of("kaleidoscopecookery:straw_hat"),
            Key.of("kaleidoscopecookery:straw_hat_flower"));

    private final JavaPlugin plugin;
    private final Map<UUID, io.papermc.paper.threadedregions.scheduler.ScheduledTask> tasks = new ConcurrentHashMap<>();

    public FarmerArmorEffectListener(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (Player player : Bukkit.getOnlinePlayers()) {
            startPlayer(player);
        }
    }

    public void shutdown() {
        for (var entry : tasks.entrySet()) {
            var task = entry.getValue();
            if (task != null && !task.isCancelled()) task.cancel();
        }
        tasks.clear();
        HandlerList.unregisterAll(this);
    }

    private void startPlayer(Player player) {
        if (!player.isOnline()) return;
        UUID uuid = player.getUniqueId();
        var existing = tasks.get(uuid);
        if (existing != null && !existing.isCancelled()) return;
        var task = SafeScheduler.runEntityAtFixedRate(plugin, player, scheduled -> {
            if (!player.isOnline() || !player.isValid()) {
                scheduled.cancel();
                tasks.remove(uuid, scheduled);
                return;
            }
            applyIfWearingSet(player);
        }, () -> tasks.remove(uuid), 20L, 20L);
        if (task != null) tasks.put(uuid, task);
    }

    private void stopPlayer(Player player) {
        var task = tasks.remove(player.getUniqueId());
        if (task != null && !task.isCancelled()) task.cancel();
    }

    private static void applyIfWearingSet(Player player) {
        if (!player.isInWater()) return;
        var inventory = player.getInventory();
        if (!matches(inventory.getItem(org.bukkit.inventory.EquipmentSlot.HEAD), STRAW_HATS)) return;
        if (!matches(inventory.getItem(org.bukkit.inventory.EquipmentSlot.CHEST), Set.of(FARMER_CHEST))) return;
        if (!matches(inventory.getItem(org.bukkit.inventory.EquipmentSlot.LEGS), Set.of(FARMER_LEGS))) return;
        if (!matches(inventory.getItem(org.bukkit.inventory.EquipmentSlot.FEET), Set.of(FARMER_BOOTS))) return;
        // ambient=true, particles=true, icon=false 与原模组 MobEffectInstance(..., true, true, false) 一致
        player.addPotionEffect(new PotionEffect(PotionEffectType.DOLPHINS_GRACE, 25, 0, true, true, false), false);
    }

    private static boolean matches(ItemStack stack, Set<Key> accepted) {
        Item item = BukkitItemManager.instance().wrap(stack);
        return !ItemUtils.isEmpty(item) && accepted.contains(item.id());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        startPlayer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        stopPlayer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        SafeScheduler.runEntity(plugin, player, () -> startPlayer(player));
    }
}

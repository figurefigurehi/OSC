package dev.orbital;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

public class OrbitalPlugin extends JavaPlugin implements Listener {
    private final Map<UUID, BukkitRunnable> casts = new HashMap<>();
    private NamespacedKey idKey;
    private NamespacedKey shotKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        idKey = new NamespacedKey(this, "rod_id");
        shotKey = new NamespacedKey(this, "shot");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        Player player = event.getPlayer();
        EquipmentSlot hand = event.getHand();
        if (!player.hasPermission("orbital.use")) return;

        if (event.getState() == PlayerFishEvent.State.FISHING) {
            if (hand != null) track(player, hand, event.getHook());
            return;
        }
        if (event.getState() == PlayerFishEvent.State.BITE || event.getState() == PlayerFishEvent.State.LURED) {
            return;
        }
        // the player pulled the rod in
        BukkitRunnable cast = casts.remove(player.getUniqueId());
        if (cast != null) cast.cancel();
        ItemStack rod = hand != null ? player.getInventory().getItem(hand) : player.getInventory().getItemInMainHand();
        if (rod.getType() != Material.FISHING_ROD) rod = player.getInventory().getItemInOffHand();
        if (rod.getType() != Material.FISHING_ROD) return;
        String shot = rod.getItemMeta().getPersistentDataContainer().get(shotKey, PersistentDataType.STRING);
        if (shot == null || !fire(player, shot)) return;
        // one shot per charge: empty the rod until its bobber is put on a plate again
        ItemMeta meta = rod.getItemMeta();
        meta.getPersistentDataContainer().remove(shotKey);
        rod.setItemMeta(meta);
    }

    /** Watches one cast. The rod is charged if the line snaps while the hook sits on a trigger. */
    private void track(Player player, EquipmentSlot hand, FishHook hook) {
        BukkitRunnable old = casts.remove(player.getUniqueId());
        if (old != null) old.cancel();

        BukkitRunnable task = new BukkitRunnable() {
            private Location trigger;
            private String shot;
            private String rodId;

            @Override
            public void run() {
                if (!player.isOnline() || player.isDead()) {
                    stop();
                    return;
                }
                if (hook.isValid()) {
                    String found = triggerAt(hook.getLocation().getBlock());
                    if (found != null) {
                        rodId = tag(player, hand);
                        shot = found;
                        trigger = hook.getLocation();
                    } else {
                        shot = null;
                    }
                    // the player may be far before the server drops the line
                    if (shot == null || !far(player, trigger)) return;
                    hook.remove();
                }
                if (shot != null && rodId != null && far(player, trigger)) charge(player, rodId, shot);
                stop();
            }

            private void stop() {
                casts.remove(player.getUniqueId(), this);
                cancel();
            }
        };
        casts.put(player.getUniqueId(), task);
        task.runTaskTimer(this, 1, 1);
    }

    private static boolean far(Player player, Location trigger) {
        return !player.getWorld().equals(trigger.getWorld())
                || player.getLocation().distanceSquared(trigger) > 30 * 30;
    }

    private static String triggerAt(Block block) {
        if (!Tag.PRESSURE_PLATES.isTagged(block.getType())) return null;
        Material under = block.getRelative(0, -1, 0).getType();
        if (under == Material.WHITE_CONCRETE) return "nuke";
        if (under == Material.BLACK_CONCRETE) return "stab";
        return null;
    }

    /** Gives this particular rod an invisible id. No name, no lore. */
    private String tag(Player player, EquipmentSlot hand) {
        ItemStack rod = player.getInventory().getItem(hand);
        if (rod.getType() != Material.FISHING_ROD) return null;
        ItemMeta meta = rod.getItemMeta();
        String id = meta.getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        if (id == null) {
            id = UUID.randomUUID().toString();
            meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, id);
            rod.setItemMeta(meta);
            player.getInventory().setItem(hand, rod);
        }
        return id;
    }

    private void charge(Player player, String id, String shot) {
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack item = player.getInventory().getItem(i);
            if (item == null || item.getType() != Material.FISHING_ROD) continue;
            ItemMeta meta = item.getItemMeta();
            if (!id.equals(meta.getPersistentDataContainer().get(idKey, PersistentDataType.STRING))) continue;
            meta.getPersistentDataContainer().set(shotKey, PersistentDataType.STRING, shot);
            item.setItemMeta(meta);
            player.getInventory().setItem(i, item);
            return;
        }
    }

    /** Returns false if there was nothing to aim at, so the charge is kept. */
    private boolean fire(Player player, String shot) {
        Block target = player.getTargetBlockExact(getConfig().getInt("range"), FluidCollisionMode.SOURCE_ONLY);
        if (target == null) return false;
        if (shot.equals("stab")) stab(player, target);
        else nuke(player, target);
        return true;
    }

    /** Ticks primed TNT needs to fall this far, using the game's own gravity and drag. */
    private static int fallTicks(double distance) {
        double velocity = 0, fallen = 0;
        int ticks = 0;
        while (fallen < distance && ticks < 400) {
            velocity += 0.04;
            fallen += velocity;
            velocity *= 0.98;
            ticks++;
        }
        return Math.max(1, ticks);
    }

    private static void tnt(Player source, Location at, Vector velocity, int fuse) {
        at.getWorld().spawn(at, TNTPrimed.class, t -> {
            t.setSource(source);
            t.setVelocity(velocity);
            t.setFuseTicks(fuse);
        });
    }

    /** A centre charge plus rings that spread out on the way down and land exactly on their circle. */
    private void nuke(Player player, Block target) {
        World world = target.getWorld();
        Location centre = target.getLocation().add(0.5, 1, 0.5);
        Location top = centre.clone().add(0, getConfig().getDouble("drop-height"), 0);

        for (int i = 0; i < getConfig().getInt("nuke.centre-tnt"); i++) {
            tnt(player, top, new Vector(), fallTicks(top.getY() - centre.getY()));
        }
        double ringGap = getConfig().getDouble("nuke.ring-gap", 6);
        double tntGap = Math.max(1, getConfig().getDouble("nuke.tnt-gap", 2.5));
        for (int ring = 1; ring <= getConfig().getInt("nuke.rings"); ring++) {
            double radius = ring * ringGap;
            int count = (int) Math.ceil(2 * Math.PI * radius / tntGap);
            for (int i = 0; i < count; i++) {
                double angle = 2 * Math.PI * i / count;
                double x = Math.cos(angle) * radius, z = Math.sin(angle) * radius;
                int ground = world.getHighestBlockYAt((int) Math.floor(centre.getX() + x),
                        (int) Math.floor(centre.getZ() + z)) + 1;
                int ticks = fallTicks(top.getY() - Math.min(ground, top.getY() - 1));
                // horizontal distance covered = speed * (1 - 0.98^ticks) / 0.02
                double reach = (1 - Math.pow(0.98, ticks)) / 0.02;
                tnt(player, top, new Vector(x / reach, 0, z / reach), ticks);
            }
        }
    }

    /** A narrow shot that drills from the surface to the bottom of the world. */
    private void stab(Player player, Block target) {
        World world = target.getWorld();
        Location surface = target.getLocation().add(0.5, 1, 0.5);
        Location top = surface.clone().add(0, getConfig().getDouble("drop-height"), 0);
        int ticks = fallTicks(top.getY() - surface.getY());

        for (int i = 0; i < 8; i++) tnt(player, top, new Vector(), ticks);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            for (double y = surface.getY() - 1; y > world.getMinHeight(); y -= 2) {
                Location at = new Location(world, surface.getX(), y, surface.getZ());
                tnt(player, at, new Vector(), 1);
            }
        }, ticks);
    }
}

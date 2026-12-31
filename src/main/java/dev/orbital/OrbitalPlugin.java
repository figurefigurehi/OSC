package dev.orbital;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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
import org.bukkit.event.entity.EntityDamageByEntityEvent;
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
    private NamespacedKey laserKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        idKey = new NamespacedKey(this, "rod_id");
        shotKey = new NamespacedKey(this, "shot");
        laserKey = new NamespacedKey(this, "laser_owner");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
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
        EquipmentSlot slot = hand != null ? hand : EquipmentSlot.HAND;
        if (player.getInventory().getItem(slot).getType() != Material.FISHING_ROD) slot = EquipmentSlot.OFF_HAND;
        ItemStack rod = player.getInventory().getItem(slot);
        if (rod.getType() != Material.FISHING_ROD) return;
        String shot = rod.getItemMeta().getPersistentDataContainer().get(shotKey, PersistentDataType.STRING);
        if (shot == null || !fire(player, shot)) return;
        // one shot per charge: empty the rod until its bobber is put on a plate again
        ItemMeta meta = rod.getItemMeta();
        meta.getPersistentDataContainer().remove(shotKey);
        rod.setItemMeta(meta);
        // replace the normal reel-in wear, so a shot costs 4 and not 4 plus vanilla's
        event.setCancelled(true);
        event.getHook().remove();
        player.damageItemStack(slot, 4);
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
        if (under == Material.RED_CONCRETE) return "laser";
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
        if (shot.equals("laser")) {
            laser(player); // goes where you face, so it needs no target block
            return true;
        }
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

    /** One centre TNT and evenly spaced rings, spreading out together as a flat disc. */
    private void nuke(Player player, Block target) {
        World world = target.getWorld();
        Location centre = target.getLocation().add(0.5, 1, 0.5);
        Location top = centre.clone().add(0, getConfig().getDouble("drop-height", 65), 0);

        int fall = fallTicks(top.getY() - centre.getY());
        // horizontal distance covered = speed * (1 - 0.98^ticks) / 0.02
        double reach = (1 - Math.pow(0.98, fall)) / 0.02;
        tnt(player, top, new Vector(), fall);

        int rings = getConfig().getInt("nuke.rings", 9);
        double ringGap = getConfig().getDouble("nuke.ring-gap", 5);
        for (int ring = 1; ring <= rings; ring++) {
            double radius = ring * ringGap;
            int count = 16 + 5 * ring; // 21 on the inner ring up to 61 on the ninth
            for (int i = 0; i < count; i++) {
                double angle = 2 * Math.PI * i / count;
                double x = Math.cos(angle) * radius, z = Math.sin(angle) * radius;
                // each one goes off when it reaches the ground under its own spot
                int ground = world.getHighestBlockYAt((int) Math.floor(centre.getX() + x),
                        (int) Math.floor(centre.getZ() + z)) + 1;
                int fuse = fallTicks(top.getY() - Math.min(ground, top.getY() - 1));
                tnt(player, top, new Vector(x / reach, 0, z / reach), fuse);
            }
        }
    }

    /** A straight vertical line of TNT through the target, all going off at once. */
    private void stab(Player player, Block target) {
        World world = target.getWorld();
        double x = target.getX() + 0.5, z = target.getZ() + 0.5;
        double highest = target.getY() + 1 + getConfig().getInt("stab.above-target", 5);
        double gap = Math.max(0.5, getConfig().getDouble("stab.tnt-gap", 1));
        for (double y = highest; y >= world.getMinHeight(); y -= gap) {
            tnt(player, new Location(world, x, y, z), new Vector(), 1);
        }
    }

    /** A stab shot turned on its side, starting a little way in front of the shooter. */
    private void laser(Player player) {
        Location from = player.getLocation().add(0, 1, 0);
        Vector direction = from.getDirection();
        // flat by default; follow-look lets it aim up and down too
        if (!getConfig().getBoolean("laser.follow-look", false)) {
            double yaw = Math.toRadians(from.getYaw());
            direction = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
        }
        double start = getConfig().getDouble("laser.start-distance", 8);
        double length = getConfig().getDouble("laser.length", 60);
        double gap = Math.max(0.5, getConfig().getDouble("laser.tnt-gap", 1));
        String owner = player.getUniqueId().toString();
        for (double d = start; d <= start + length; d += gap) {
            Location at = from.clone().add(direction.clone().multiply(d));
            at.getWorld().spawn(at, TNTPrimed.class, t -> {
                t.setSource(player);
                t.setVelocity(new Vector());
                t.setGravity(false);
                t.setFuseTicks(1);
                t.getPersistentDataContainer().set(laserKey, PersistentDataType.STRING, owner);
            });
        }
    }

    /** Caps what your own laser can do to you. */
    @EventHandler(ignoreCancelled = true)
    public void onLaserDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof TNTPrimed tnt) || !(event.getEntity() instanceof Player player)) return;
        String owner = tnt.getPersistentDataContainer().get(laserKey, PersistentDataType.STRING);
        if (!player.getUniqueId().toString().equals(owner)) return;
        double most = getConfig().getDouble("laser.self-damage", 1); // 1 = half a heart
        if (most <= 0) event.setCancelled(true);
        else if (event.getDamage() > most) event.setDamage(most);
    }
}

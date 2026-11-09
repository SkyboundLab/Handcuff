package dev.handcuff;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * Stops a handcuffed player moving under their own power, stops them
 * escaping the leash by teleporting, portal, vehicle or flight, and stops
 * them fighting back: a cuffed player cannot deal damage (melee, bow,
 * projectiles, TNT, potions, fire), cannot shoot or throw projectiles,
 * and cannot interact with the world (place/break blocks, buckets, or
 * right-click use) while cuffed.
 *
 * The leash tick (HandcuffManager.tick) moves them with a plugin teleport;
 * those teleports are marked via markPulling() and are allowed through.
 */
public class HandcuffListener implements Listener {

    private final HandcuffManager manager;

    public HandcuffListener(HandcuffManager manager) {
        this.manager = manager;
    }

    /**
     * Vanilla-friendly cuffing: no command needed.
     * <ul>
     *   <li>Right-click a player while holding a lead (the configured
     *   cuff item) to handcuff them — just like leading a mob.</li>
     *   <li>Right-click them again with the lead to release them.</li>
     *   <li>Right-click them with shears to cut them free, like cutting
     *   a lead — the shears take 1 durability, as in vanilla.</li>
     * </ul>
     * The config lists still decide who may cuff / be cuffed, and only
     * the original cuffer may release someone. Anything that
     * is not a cuff attempt is left alone, so normal right-clicking
     * (trading, etc.) still works.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player cuffer = event.getPlayer();
        // A handcuffed player cannot use their hands at all — they cannot
        // cuff or release anyone, fight back, or interact with entities.
        if (manager.isCuffed(cuffer.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.interactionEnabled()) return;
        if (event.getHand() != EquipmentSlot.HAND) return; // main hand only; off-hand fires too
        if (!(event.getRightClicked() instanceof Player target)) return;
        if (target.getUniqueId().equals(cuffer.getUniqueId())) return;

        ItemStack held = cuffer.getInventory().getItemInMainHand();
        Material heldType = held.getType();

        if (manager.isCuffed(target.getUniqueId())) {
            // Release: shears cut the cuff free, lead toggles it off.
            if (heldType == Material.SHEARS) {
                if (!manager.canUncuff(cuffer, target.getUniqueId())) {
                    cuffer.sendMessage(Component.text("Only " + manager.nameOf(manager.cuffOf(target.getUniqueId()).cuffer())
                            + " can release " + target.getName() + ".", NamedTextColor.RED));
                    event.setCancelled(true);
                    return;
                }
                damageHeld(cuffer, held);
                manager.uncuff(target.getUniqueId());
                cuffer.sendMessage(Component.text("You cut " + target.getName() + " free with your shears.", NamedTextColor.GREEN));
                event.setCancelled(true);
                return;
            }
            if (heldType == manager.cuffItem()) {
                if (!manager.canUncuff(cuffer, target.getUniqueId())) {
                    cuffer.sendMessage(Component.text("Only " + manager.nameOf(manager.cuffOf(target.getUniqueId()).cuffer())
                            + " can release " + target.getName() + ".", NamedTextColor.RED));
                    event.setCancelled(true);
                    return;
                }
                manager.uncuff(target.getUniqueId());
                event.setCancelled(true);
            }
            return;
        }

        // Not cuffed: only a lead (or the configured item) cuffs.
        if (heldType != manager.cuffItem()) return;
        if (manager.requireSneak() && !cuffer.isSneaking()) return;

        // A denied cuff attempt fails silently — no message, just like
        // right-clicking a player with a lead does nothing in vanilla.
        // (Releasing someone you are not allowed to release still tells
        // you why, see the cuffed branch above.)
        if (!cuffer.hasPermission("handcuff.use")) {
            event.setCancelled(true);
            return;
        }
        if (!manager.canCuff(cuffer.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.canBeCuffed(target.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        manager.cuff(cuffer, target);
        if (manager.consumeCuffItem() && cuffer.getGameMode() != GameMode.CREATIVE) {
            held.setAmount(held.getAmount() - 1);
            cuffer.getInventory().setItemInMainHand(held);
        }
        event.setCancelled(true);
    }

    /** Damage the held item by 1 (shears), breaking it at max durability — vanilla behaviour. */
    private void damageHeld(Player player, ItemStack held) {
        if (player.getGameMode() == GameMode.CREATIVE) return;
        if (!(held.getItemMeta() instanceof Damageable damageable)) return;
        damageable.setDamage(damageable.getDamage() + 1);
        held.setItemMeta(damageable);
        if (damageable.getDamage() >= held.getType().getMaxDurability()) {
            held.setAmount(0);
        }
        player.getInventory().setItemInMainHand(held);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!manager.isCuffed(player.getUniqueId())) return;
        if (manager.isPulling(player.getUniqueId())) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) return;
        // Looking around is fine; any change of position is not.
        if (from.getX() == to.getX() && from.getY() == to.getY() && from.getZ() == to.getZ()) return;
        Location frozen = from.clone();
        frozen.setYaw(to.getYaw());
        frozen.setPitch(to.getPitch());
        event.setTo(frozen);
        manager.notifyFrozen(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (!manager.isCuffed(player.getUniqueId())) return;
        // Leash pulls are plugin teleports flagged by the manager.
        if (manager.isPulling(player.getUniqueId())
                && event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        event.setCancelled(true);
        manager.notifyFrozen(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        if (manager.isCuffed(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            manager.notifyFrozen(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player
                && manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyFrozen(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        Player player = event.getPlayer();
        if (manager.isCuffed(player.getUniqueId()) && event.isFlying()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player player
                && manager.isCuffed(player.getUniqueId()) && event.isGliding()) {
            event.setCancelled(true);
        }
    }

    /**
     * Resolve the player who actually caused {@code entity}, if any: the
     * player themselves, a projectile's shooter, a lingering cloud's source,
     * or primed TNT's source. Used so indirect fight-backs (bow, potion,
     * TNT, flame) are still attributed to the cuffed player.
     */
    private Player attackerOf(Entity entity) {
        if (entity == null) return null;
        if (entity instanceof Player player) return player;
        if (entity instanceof Projectile projectile) {
            return projectile.getShooter() instanceof Player player ? player : null;
        }
        if (entity instanceof AreaEffectCloud cloud) {
            return cloud.getSource() instanceof Player player ? player : null;
        }
        if (entity instanceof TNTPrimed tnt) {
            Entity source = tnt.getSource();
            return source != null ? attackerOf(source) : null;
        }
        return null;
    }

    /**
     * A handcuffed player cannot fight back: any damage they deal — melee,
     * arrows, tridents, snowballs, potions, fireballs, or TNT they primed —
     * is cancelled. Damage dealt to them is unaffected.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Player attacker = attackerOf(event.getDamager());
        if (attacker != null && manager.isCuffed(attacker.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(attacker);
        }
    }

    /** Flame arrows / fire charges cannot set anyone on fire while cuffed. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCombustByEntity(EntityCombustByEntityEvent event) {
        Player combustor = attackerOf(event.getCombuster());
        if (combustor != null && manager.isCuffed(combustor.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(combustor);
        }
    }

    /** Lingering potions cannot apply effects while cuffed. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAreaEffectCloudApply(AreaEffectCloudApplyEvent event) {
        Player source = attackerOf(event.getEntity());
        if (source != null && manager.isCuffed(source.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(source);
        }
    }

    /** Bows and crossbows cannot fire while cuffed (damage is also cancelled above). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onShootBow(EntityShootBowEvent event) {
        if (event.getEntity() instanceof Player player
                && manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    /** Projectiles (potions, snowballs, eggs, ...) cannot be launched while cuffed. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        Player shooter = attackerOf(event.getEntity());
        if (shooter != null && manager.isCuffed(shooter.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(shooter);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerLaunchProjectile(PlayerLaunchProjectileEvent event) {
        Player player = event.getPlayer();
        if (manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    /**
     * A handcuffed player cannot use the world to fight back: no placing
     * blocks (TNT, anvil, lava blocks, ...), no breaking blocks (dropping
     * the cuffer), no buckets (lava), no lighting blocks on fire, and no
     * block/air interaction at all (flint & steel, beds, ...). Damage is
     * cancelled above as well; these stop the fight before it starts.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null && manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (player != null && manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Player player = event.getPlayer();
        if (manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        Player player = event.getPlayer();
        if (player != null && manager.isCuffed(player.getUniqueId())) {
            event.setCancelled(true);
            manager.notifyCantFight(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!manager.isCuffed(player.getUniqueId())) return;
        // Re-apply the freeze after a relog (walk speed is not persisted).
        manager.applyFreeze(player);
        player.sendMessage(net.kyori.adventure.text.Component.text(
                "You are still handcuffed by " + manager.nameOf(manager.cuffOf(player.getUniqueId()).cuffer())
                        + ". You cannot move.", net.kyori.adventure.text.format.NamedTextColor.RED));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (manager.isCuffed(player.getUniqueId())) {
            // Cuff persists; the freeze is re-applied on rejoin.
            return;
        }
        // If a cuffer logs out, their prisoners stay cuffed until they
        // return — tell the cuffed players.
        for (HandcuffManager.Cuff cuff : manager.cuffs().values()) {
            if (cuff.cuffer().equals(player.getUniqueId())) {
                Player cuffed = org.bukkit.Bukkit.getPlayer(cuff.cuffed());
                if (cuffed != null) {
                    cuffed.sendMessage(net.kyori.adventure.text.Component.text(
                            player.getName() + " logged out. You are still handcuffed.",
                            net.kyori.adventure.text.format.NamedTextColor.YELLOW));
                }
            }
        }
    }
}

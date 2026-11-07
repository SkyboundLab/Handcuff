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
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * Stops a handcuffed player moving under their own power, and stops them
 * escaping the leash by teleporting, portal, vehicle or flight.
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
     * the original cuffer or an admin may release someone. Anything that
     * is not a cuff attempt is left alone, so normal right-clicking
     * (trading, etc.) still works.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (!manager.interactionEnabled()) return;
        if (event.getHand() != EquipmentSlot.HAND) return; // main hand only; off-hand fires too
        if (!(event.getRightClicked() instanceof Player target)) return;
        Player cuffer = event.getPlayer();
        if (target.getUniqueId().equals(cuffer.getUniqueId())) return;

        ItemStack held = cuffer.getInventory().getItemInMainHand();
        Material heldType = held.getType();

        if (manager.isCuffed(target.getUniqueId())) {
            // Release: shears cut the cuff free, lead toggles it off.
            if (heldType == Material.SHEARS) {
                if (!manager.canUncuff(cuffer, target.getUniqueId())) {
                    cuffer.sendMessage(Component.text("Only " + manager.nameOf(manager.cuffOf(target.getUniqueId()).cuffer())
                            + ", or an admin, can release " + target.getName() + ".", NamedTextColor.RED));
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
                            + ", or an admin, can release " + target.getName() + ".", NamedTextColor.RED));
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
        // Cuffing costs one lead from the inventory (held stack first);
        // without one it fails silently, like a denied cuff.
        manager.cuff(cuffer, target);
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

    /**
     * The lead rope is held by an invisible slime (see HandcuffManager):
     * it cannot be hurt, and the rope cannot be broken by unleashing it.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLeadSlimeDamage(EntityDamageEvent event) {
        if (manager.isLeadSlime(event.getEntity().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onUnleash(PlayerUnleashEntityEvent event) {
        if (manager.isLeadSlime(event.getEntity().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /**
     * Death ends a cuff, like BetterPlayerLeads: a dead cuffer drops
     * their prisoners (the lead is returned), a dead prisoner is freed.
     */
    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player dead = event.getEntity();
        if (manager.isCuffed(dead.getUniqueId())) {
            manager.uncuff(dead.getUniqueId());
        }
        for (HandcuffManager.Cuff cuff : java.util.List.copyOf(manager.cuffs().values())) {
            if (cuff.cuffer().equals(dead.getUniqueId())) {
                manager.uncuff(cuff.cuffed());
            }
        }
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
        // return or an admin releases them — tell the cuffed players.
        for (HandcuffManager.Cuff cuff : manager.cuffs().values()) {
            if (cuff.cuffer().equals(player.getUniqueId())) {
                Player cuffed = org.bukkit.Bukkit.getPlayer(cuff.cuffed());
                if (cuffed != null) {
                    cuffed.sendMessage(net.kyori.adventure.text.Component.text(
                            player.getName() + " logged out. You are still handcuffed — an admin can release you with /unhandcuff.",
                            net.kyori.adventure.text.format.NamedTextColor.YELLOW));
                }
            }
        }
    }
}

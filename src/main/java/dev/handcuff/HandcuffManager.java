package dev.handcuff;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Core Handcuff state: who may cuff / be cuffed (config), who is cuffed
 * right now, the leash follow tick, and persistence to cuffs.yml.
 *
 * A cuff is cuffer-UUID -> cuffed-UUID. The cuffed player cannot move
 * (see HandcuffListener) and the tick below drags them after the cuffer
 * whenever they get too far away — the leash.
 *
 * The leash is shown the way BetterPlayerLeads does it: an invisible,
 * size-1 slime sits at the cuffed player's eye and is leashed to the
 * cuffer, so every client renders a real vanilla lead rope from cuffer
 * to cuffed. Set leash.visual to PARTICLES for the old dotted line,
 * or NONE for no visual at all.
 */
public class HandcuffManager {

    public enum Mode { ALL, LIST }

    /** What the leash looks like. Changeable in config.yml, no restart needed. */
    public enum Visual { LEAD, PARTICLES, NONE }

    public record Cuff(UUID cuffer, UUID cuffed, long sinceMillis, boolean leadTaken) {
        public Cuff(UUID cuffer, UUID cuffed, long sinceMillis) {
            this(cuffer, cuffed, sinceMillis, false);
        }
    }

    private final HandcuffPlugin plugin;
    private final NamespacedKey leadMarkerKey;

    private Mode cufferMode = Mode.LIST;
    private Set<UUID> cufferUuids = Set.of();
    private Mode targetMode = Mode.ALL;
    private Set<UUID> targetUuids = Set.of();

    private double followDistance = 2.0;
    private double pullDistance = 3.0;
    private double teleportDistance = 12.0;
    private Visual visual = Visual.LEAD;
    private boolean persistCuffs = true;

    // The lead itself: cuffing costs one lead from the cuffer's inventory.
    private boolean leadCost = true;
    private boolean returnLeadOnRelease = true;

    // Vanilla interaction (right-click with a lead). See HandcuffListener.
    private boolean interactionEnabled = true;
    private Material cuffItem = Material.LEAD;
    private boolean requireSneak = false;

    /** cuffed UUID -> cuff. */
    private final Map<UUID, Cuff> cuffs = new ConcurrentHashMap<>();
    /** cuffed UUID -> walk/fly speed before cuffing, restored on release. */
    private final Map<UUID, Float> savedWalkSpeed = new HashMap<>();
    private final Map<UUID, Float> savedFlySpeed = new HashMap<>();
    /** UUIDs currently being moved by the leash tick (teleport in flight). */
    private final Map<UUID, Long> pullingUntil = new ConcurrentHashMap<>();
    /** UUIDs -> last "you are handcuffed" message, to avoid spamming chat. */
    private final Map<UUID, Long> lastFrozenMessage = new HashMap<>();
    /** cuffed UUID -> the invisible slime rendering their lead rope. */
    private final Map<UUID, UUID> leadSlimes = new ConcurrentHashMap<>();
    /** slime UUID -> cuffed UUID (reverse lookup, for damage/unleash guards). */
    private final Map<UUID, UUID> slimeToCuffed = new ConcurrentHashMap<>();

    public HandcuffManager(HandcuffPlugin plugin) {
        this.plugin = plugin;
        this.leadMarkerKey = new NamespacedKey(plugin, "handcuff-lead");
    }

    // ---- Config ----

    public void loadConfig() {
        plugin.reloadConfig();
        cufferMode = parseMode(plugin.getConfig().getString("cuffers.mode", "LIST"), Mode.LIST, "cuffers.mode");
        cufferUuids = parseUuidList(plugin.getConfig().getStringList("cuffers.players"), "cuffers.players");
        targetMode = parseMode(plugin.getConfig().getString("targets.mode", "ALL"), Mode.ALL, "targets.mode");
        targetUuids = parseUuidList(plugin.getConfig().getStringList("targets.players"), "targets.players");
        followDistance = Math.max(0.5, plugin.getConfig().getDouble("leash.follow-distance", 2.0));
        pullDistance = Math.max(followDistance, plugin.getConfig().getDouble("leash.pull-distance", 3.0));
        teleportDistance = Math.max(pullDistance, plugin.getConfig().getDouble("leash.teleport-distance", 12.0));
        visual = parseVisual(plugin.getConfig().getString("leash.visual", null));
        persistCuffs = plugin.getConfig().getBoolean("persist-cuffs", true);
        // lead.cost replaced the old interaction.consume-cuff-item key;
        // the old key still works if the new one is absent.
        leadCost = plugin.getConfig().getBoolean("lead.cost",
                plugin.getConfig().getBoolean("interaction.consume-cuff-item", true));
        returnLeadOnRelease = plugin.getConfig().getBoolean("lead.return-on-release", true);
        interactionEnabled = plugin.getConfig().getBoolean("interaction.enabled", true);
        cuffItem = parseMaterial(plugin.getConfig().getString("interaction.cuff-item", "LEAD"), Material.LEAD);
        requireSneak = plugin.getConfig().getBoolean("interaction.require-sneak", false);
        // Switching away from the real lead removes every lead rope.
        if (visual != Visual.LEAD) removeAllLeadVisuals();
        plugin.getLogger().info("Handcuff interaction: " + (interactionEnabled
                ? "right-click with " + cuffItem + (requireSneak ? " while sneaking" : "")
                + ", shears cut a cuff free."
                : "disabled, commands only."));
        plugin.getLogger().info("Handcuff config: cuffers=" + cufferMode
                + " (" + cufferUuids.size() + " listed), targets=" + targetMode
                + " (" + targetUuids.size() + " listed), leash visual=" + visual
                + " follow=" + followDistance + " pull=" + pullDistance + " teleport=" + teleportDistance
                + ", lead cost=" + leadCost + " return-on-release=" + returnLeadOnRelease + ".");
    }

    private Visual parseVisual(String raw) {
        if (raw == null) {
            // Old configs used leash.particles: true/false.
            if (plugin.getConfig().contains("leash.particles")
                    && !plugin.getConfig().getBoolean("leash.particles", true)) return Visual.NONE;
            return Visual.LEAD;
        }
        try {
            return Visual.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Handcuff: unknown leash.visual '" + raw + "', using LEAD.");
            return Visual.LEAD;
        }
    }

    private Mode parseMode(String raw, Mode fallback, String path) {
        if (raw == null) return fallback;
        try {
            return Mode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Handcuff: unknown " + path + " '" + raw + "', using " + fallback + ".");
            return fallback;
        }
    }

    private Set<UUID> parseUuidList(List<String> raw, String path) {
        Set<UUID> out = new HashSet<>();
        for (String s : raw) {
            if (s == null || s.isBlank()) continue;
            try {
                out.add(UUID.fromString(s.trim()));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("Handcuff: ignoring invalid UUID in " + path + ": '" + s + "'.");
            }
        }
        return out;
    }

    public boolean canCuff(UUID player) {
        if (player == null) return false;
        return cufferMode == Mode.ALL || cufferUuids.contains(player);
    }

    public boolean canBeCuffed(UUID player) {
        if (player == null) return false;
        return targetMode == Mode.ALL || targetUuids.contains(player);
    }

    private Material parseMaterial(String raw, Material fallback) {
        if (raw == null) return fallback;
        // "NONE" / "AIR" means an empty hand.
        if (raw.trim().equalsIgnoreCase("none") || raw.trim().equalsIgnoreCase("air")) return Material.AIR;
        Material parsed = Material.matchMaterial(raw.trim().toUpperCase(Locale.ROOT));
        if (parsed == null) {
            plugin.getLogger().warning("Handcuff: unknown interaction.cuff-item '" + raw + "', using " + fallback + ".");
            return fallback;
        }
        return parsed;
    }

    public Mode cufferMode() { return cufferMode; }
    public Mode targetMode() { return targetMode; }
    public Set<UUID> cufferUuids() { return Set.copyOf(cufferUuids); }
    public Set<UUID> targetUuids() { return Set.copyOf(targetUuids); }
    public boolean interactionEnabled() { return interactionEnabled; }
    public Material cuffItem() { return cuffItem; }
    public boolean requireSneak() { return requireSneak; }
    public Visual visual() { return visual; }
    public boolean leadCost() { return leadCost; }

    /** Is this entity one of our invisible lead slimes? */
    public boolean isLeadSlime(UUID entityId) {
        return entityId != null && slimeToCuffed.containsKey(entityId);
    }

    /** May {@code sender} release {@code cuffed}? Original cuffer, console, or handcuff.admin. */
    public boolean canUncuff(CommandSender sender, UUID cuffed) {
        if (!(sender instanceof Player p)) return true; // console
        if (sender.hasPermission("handcuff.admin")) return true;
        Cuff cuff = cuffs.get(cuffed);
        return cuff != null && cuff.cuffer().equals(p.getUniqueId());
    }

    // ---- Cuff state ----

    public boolean isCuffed(UUID player) {
        return player != null && cuffs.containsKey(player);
    }

    public Cuff cuffOf(UUID cuffed) {
        return cuffs.get(cuffed);
    }

    public Map<UUID, Cuff> cuffs() {
        return Map.copyOf(cuffs);
    }

    /**
     * Cuff {@code target} to {@code cuffer}. Caller must have checked
     * permissions/config. Cuffing costs one lead from the cuffer's
     * inventory (held stack first, like BetterPlayerLeads); without a
     * lead it fails silently and returns false.
     */
    public boolean cuff(Player cuffer, Player target) {
        // Creative players don't pay the lead cost (and get none back).
        boolean leadTaken = false;
        if (leadCost && cuffer.getGameMode() != org.bukkit.GameMode.CREATIVE) {
            leadTaken = takeLead(cuffer);
            if (!leadTaken) return false;
        }
        UUID cuffedId = target.getUniqueId();
        cuffs.put(cuffedId, new Cuff(cuffer.getUniqueId(), cuffedId, System.currentTimeMillis(), leadTaken));
        applyFreeze(target);
        spawnLeadVisual(cuffer, target);
        saveCuffs();
        target.sendMessage(Component.text("You have been handcuffed by " + cuffer.getName()
                + ". You cannot move — they will lead you around.", NamedTextColor.RED));
        cuffer.sendMessage(Component.text("You handcuffed " + target.getName() + ". Walk away and they will follow on the leash.",
                NamedTextColor.GREEN));
        plugin.getLogger().info(cuffer.getName() + " handcuffed " + target.getName() + ".");
        return true;
    }

    /** Take one lead from the cuffer's inventory (held stack first). */
    private boolean takeLead(Player cuffer) {
        ItemStack held = cuffer.getInventory().getItemInMainHand();
        if (held.getType() == Material.LEAD) {
            int left = held.getAmount() - 1;
            cuffer.getInventory().setItemInMainHand(
                    left <= 0 ? new ItemStack(Material.AIR) : new ItemStack(Material.LEAD, left));
            return true;
        }
        ItemStack[] contents = cuffer.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (stack != null && stack.getType() == Material.LEAD) {
                if (stack.getAmount() <= 1) {
                    contents[i] = null;
                } else {
                    stack.setAmount(stack.getAmount() - 1);
                }
                cuffer.getInventory().setContents(contents);
                return true;
            }
        }
        return false;
    }

    /** Give the spent lead back to the cuffer (or drop it at their feet). */
    private void returnLead(UUID cufferId, Location fallback) {
        if (!returnLeadOnRelease) return;
        Player cuffer = Bukkit.getPlayer(cufferId);
        if (cuffer != null && cuffer.isOnline() && !cuffer.isDead()) {
            java.util.Map<Integer, ItemStack> leftover =
                    cuffer.getInventory().addItem(new ItemStack(Material.LEAD));
            for (ItemStack item : leftover.values()) {
                cuffer.getWorld().dropItemNaturally(cuffer.getLocation(), item);
            }
            return;
        }
        if (fallback != null && fallback.getWorld() != null) {
            fallback.getWorld().dropItemNaturally(fallback, new ItemStack(Material.LEAD));
        }
    }

    /** Release {@code cuffed}. Returns false if they were not cuffed. */
    public boolean uncuff(UUID cuffedId) {
        Cuff removed = cuffs.remove(cuffedId);
        if (removed == null) return false;
        removeLeadVisual(cuffedId);
        Player cuffed = Bukkit.getPlayer(cuffedId);
        Location leadDropAt = cuffed != null ? cuffed.getLocation() : null;
        if (cuffed != null) {
            removeFreeze(cuffed);
            cuffed.sendMessage(Component.text("Your handcuffs have been removed. You can move again.", NamedTextColor.GREEN));
        }
        if (removed.leadTaken()) returnLead(removed.cuffer(), leadDropAt);
        Player cuffer = Bukkit.getPlayer(removed.cuffer());
        if (cuffer != null && !cuffer.getUniqueId().equals(cuffedId)) {
            cuffer.sendMessage(Component.text(nameOf(cuffedId) + " is no longer handcuffed.", NamedTextColor.YELLOW));
        }
        saveCuffs();
        plugin.getLogger().info(nameOf(cuffedId) + " uncuffed (was cuffed by " + nameOf(removed.cuffer()) + ").");
        return true;
    }

    /** Release everyone, e.g. on disable when persistence is off. */
    public void uncuffAll() {
        List<UUID> ids = new ArrayList<>(cuffs.keySet());
        for (UUID id : ids) uncuff(id);
    }

    public String nameOf(UUID uuid) {
        if (uuid == null) return "?";
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        String offline = Bukkit.getOfflinePlayer(uuid).getName();
        return offline != null ? offline : uuid.toString();
    }

    // ---- Freeze / unfreeze ----

    /** Stop the player moving under their own power. Restored by removeFreeze. */
    public void applyFreeze(Player player) {
        savedWalkSpeed.putIfAbsent(player.getUniqueId(), player.getWalkSpeed());
        savedFlySpeed.putIfAbsent(player.getUniqueId(), player.getFlySpeed());
        player.setWalkSpeed(0.0f);
        player.setFlySpeed(0.0f);
        player.setAllowFlight(false);
        player.setFlying(false);
        player.setGliding(false);
        if (player.isInsideVehicle()) {
            player.leaveVehicle();
        }
    }

    public void removeFreeze(Player player) {
        Float walk = savedWalkSpeed.remove(player.getUniqueId());
        Float fly = savedFlySpeed.remove(player.getUniqueId());
        player.setWalkSpeed(walk != null ? walk : 0.2f);
        player.setFlySpeed(fly != null ? fly : 0.1f);
    }

    /** Throttled "you are handcuffed" notice for a frozen move attempt. */
    public void notifyFrozen(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastFrozenMessage.get(player.getUniqueId());
        if (last != null && now - last < 2000L) return;
        lastFrozenMessage.put(player.getUniqueId(), now);
        player.sendActionBar(Component.text("You are handcuffed — you cannot move.", NamedTextColor.RED));
    }

    // ---- Leash pull ----

    public void markPulling(UUID cuffed) {
        pullingUntil.put(cuffed, System.currentTimeMillis() + 250L);
    }

    public boolean isPulling(UUID cuffed) {
        Long until = pullingUntil.get(cuffed);
        return until != null && System.currentTimeMillis() < until;
    }

    /** Runs every tick: drag each cuffed player after their cuffer. */
    public void tick() {
        for (Cuff cuff : List.copyOf(cuffs.values())) {
            Player cuffer = Bukkit.getPlayer(cuff.cuffer());
            Player cuffed = Bukkit.getPlayer(cuff.cuffed());
            if (cuffer == null || cuffed == null || !cuffer.isOnline() || !cuffed.isOnline()) {
                // Nobody to show a lead to while either side is offline.
                removeLeadVisual(cuff.cuffed());
                continue;
            }

            Location cufferLoc = cuffer.getLocation();
            Location cuffedLoc = cuffed.getLocation();

            // The visual follows the cuffed player even while standing still.
            if (visual == Visual.LEAD) {
                updateLeadVisual(cuff, cuffer, cuffed);
            } else if (visual == Visual.PARTICLES) {
                drawLeash(cufferLoc, cuffedLoc);
            }

            // Different world / dimension: snap straight to the cuffer.
            if (!cuffedLoc.getWorld().equals(cufferLoc.getWorld())) {
                pullTo(cuffed, safeSpot(cufferLoc, cufferLoc));
                continue;
            }

            double distance = cuffedLoc.distance(cufferLoc);
            if (distance <= pullDistance) continue;

            Location target;
            if (distance > teleportDistance) {
                target = safeSpot(cufferLoc, cufferLoc);
            } else {
                // Trail followDistance behind the cuffer, on the cuffer->cuffed line.
                Vector dir = cuffedLoc.toVector().subtract(cufferLoc.toVector());
                dir.setY(0);
                if (dir.lengthSquared() < 0.01) {
                    dir = cufferLoc.getDirection().multiply(-1);
                    dir.setY(0);
                }
                dir.normalize().multiply(followDistance);
                Location stepped = cufferLoc.clone().add(dir);
                stepped.setY(cufferLoc.getY());
                // Keep the cuffed player's look direction; only the position moves.
                stepped.setYaw(cuffedLoc.getYaw());
                stepped.setPitch(cuffedLoc.getPitch());
                target = safeSpot(stepped, cufferLoc);
                // If the stepped spot would put them at a different height than
                // the cuffer (e.g. cuffer walked up a step), prefer the cuffer's Y
                // when the block there is free, so they don't float / sink.
                if (Math.abs(target.getY() - cufferLoc.getY()) > 1.5) {
                    Location atCufferY = target.clone();
                    atCufferY.setY(cufferLoc.getY());
                    if (isFree(atCufferY)) target = atCufferY;
                }
            }
            pullTo(cuffed, target);
        }
    }

    private void pullTo(Player cuffed, Location target) {
        // Keep their look direction when we drag them.
        Location from = cuffed.getLocation();
        target.setYaw(from.getYaw());
        target.setPitch(from.getPitch());
        markPulling(cuffed.getUniqueId());
        cuffed.teleport(target);
    }

    private boolean isFree(Location loc) {
        World world = loc.getWorld();
        if (world == null) return false;
        return world.getBlockAt(loc).isPassable()
                && world.getBlockAt(loc.clone().add(0, 1, 0)).isPassable();
    }

    private Location safeSpot(Location wanted, Location fallback) {
        if (isFree(wanted)) return wanted;
        // Try one block up (e.g. cuffer stepped up onto a slab).
        Location up = wanted.clone().add(0, 1, 0);
        if (isFree(up)) return up;
        return fallback;
    }

    private void drawLeash(Location a, Location b) {
        if (a.getWorld() == null || !a.getWorld().equals(b.getWorld())) return;
        try {
            double distance = a.distance(b);
            if (distance < 1.0 || distance > teleportDistance) return;
            int steps = Math.min(12, Math.max(2, (int) (distance * 2)));
            World world = a.getWorld();
            for (int i = 1; i < steps; i++) {
                double t = (double) i / steps;
                Location p = a.clone().add(b.clone().subtract(a).multiply(t));
                world.spawnParticle(Particle.DUST,
                        p, 1, 0, 0, 0, 0,
                        new Particle.DustOptions(Color.fromRGB(120, 120, 120), 0.6f));
            }
        } catch (Exception e) {
            // Particles are cosmetic; never let them break the leash tick.
            plugin.getLogger().warning("Handcuff: leash particles failed: " + e.getMessage());
        }
    }

    // ---- Real lead visual (BetterPlayerLeads style) ----
    //
    // The client only renders a lead rope between a leash holder and a
    // leashed entity, and players cannot be leashed in vanilla. So, like
    // BetterPlayerLeads, we spawn an invisible, size-1 slime at the
    // cuffed player's eye and leash *it* to the cuffer. The rope the
    // client draws then runs cuffer -> cuffed player, a genuine vanilla
    // lead. The slime has no AI, makes no sound, cannot be hit, cannot
    // collide, and is tagged so stray ones can be cleaned up on start.
    //
    // Vanilla breaks a leash — dropping a lead item — when the leashed
    // entity gets more than 10 blocks from its holder, including when
    // it is teleported that far. v1.2.0 kept the rope attached while
    // teleporting the slime up to 12 blocks (and re-attached it every
    // tick even when out of range), so the rope kept breaking, dropping
    // leads, and stray slimes piled up as replacements spawned. The
    // rules below make that impossible:
    //   * the lead is only ever attached while the slime is within 9
    //     blocks of the cuffer;
    //   * the leash is detached (API detach drops nothing) before the
    //     slime is teleported, and only re-attached once it is close;
    //   * the slime is only teleported when it has actually drifted
    //     from the anchor, and a failed teleport drops that slime
    //     instead of leaving it stranded;
    //   * a replacement is never spawned while a marked slime is
    //     already near the anchor — it is re-adopted instead.

    /** Vanilla breaks a leash past 10 blocks; stay a block inside that. */
    private static final double LEASH_SAFE_RANGE = 9.0;
    /** Only move the slime when it has drifted this far from the anchor. */
    private static final double SLIME_MOVE_THRESHOLD = 0.75;

    private Team noCollisionTeam() {
        try {
            Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
            Team team = board.getTeam("handcuff-nocollision");
            if (team == null) {
                team = board.registerNewTeam("handcuff-nocollision");
                team.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
            }
            return team;
        } catch (Exception e) {
            return null;
        }
    }

    /** Where the rope attaches: just below the eyes, half a block back. */
    private Location leadAnchor(Player cuffed) {
        Location eye = cuffed.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        return eye.clone().subtract(0, 0.5, 0).subtract(dir.clone().multiply(0.5));
    }

    private void spawnLeadVisual(Player cuffer, Player cuffed) {
        if (visual != Visual.LEAD) return;
        if (!cuffer.isOnline() || !cuffed.isOnline()) return;
        Location anchor = leadAnchor(cuffed);
        // Too far to leash: don't spawn yet — the pull brings them close
        // and the tick spawns the rope then.
        if (!anchor.getWorld().equals(cuffer.getWorld())
                || anchor.distance(cuffer.getLocation()) > LEASH_SAFE_RANGE) return;
        removeLeadVisual(cuffed.getUniqueId());
        removeStrayLeadVisualsNear(anchor, 8);
        try {
            Slime slime = cuffed.getWorld().spawn(anchor, Slime.class, entity -> {
                entity.setSize(1);
                entity.setAI(false);
                entity.setSilent(true);
                entity.setInvisible(true);
                entity.setInvulnerable(true);
                entity.setVisualFire(false);
                entity.setCollidable(false);
                entity.setRemoveWhenFarAway(false);
                entity.getCollidableExemptions().clear();
                entity.getPersistentDataContainer().set(leadMarkerKey, PersistentDataType.BYTE, (byte) 1);
            });
            slime.setLeashHolder(cuffer);
            leadSlimes.put(cuffed.getUniqueId(), slime.getUniqueId());
            slimeToCuffed.put(slime.getUniqueId(), cuffed.getUniqueId());
            Team team = noCollisionTeam();
            if (team != null) team.addEntry(slime.getUniqueId().toString());
        } catch (Exception e) {
            plugin.getLogger().warning("Handcuff: could not spawn lead visual for "
                    + cuffed.getName() + ": " + e.getMessage());
        }
    }

    private void updateLeadVisual(Cuff cuff, Player cuffer, Player cuffed) {
        Location anchor = leadAnchor(cuffed);
        boolean inRange = anchor.getWorld().equals(cuffer.getWorld())
                && anchor.distance(cuffer.getLocation()) <= LEASH_SAFE_RANGE;

        UUID slimeId = leadSlimes.get(cuff.cuffed());
        Entity found = slimeId == null ? null : Bukkit.getEntity(slimeId);
        Slime slime = found instanceof Slime s && !s.isDead() && s.isValid() ? s : null;
        if (slime == null) {
            // Never spawn a second slime while a marked one is already
            // sitting at the anchor (e.g. after a cross-world teleport
            // the tracked lookup missed it) — re-adopt it instead.
            slime = adoptNearbyLeadSlime(cuffed, anchor);
            if (slime == null) {
                if (inRange) spawnLeadVisual(cuffer, cuffed);
                return;
            }
        }

        // Move the slime only when it has actually drifted from the anchor.
        boolean sameWorld = slime.getLocation().getWorld() != null
                && slime.getLocation().getWorld().equals(anchor.getWorld());
        double driftSq = sameWorld ? slime.getLocation().distanceSquared(anchor) : Double.MAX_VALUE;
        if (driftSq > SLIME_MOVE_THRESHOLD * SLIME_MOVE_THRESHOLD) {
            // Detach before teleporting: a leash active across a long
            // teleport breaks in vanilla and drops a lead item. Detaching
            // through the API drops nothing.
            if (slime instanceof io.papermc.paper.entity.Leashable leashable) {
                leashable.setLeashHolder(null);
            }
            boolean moved = false;
            try {
                moved = slime.teleport(anchor);
            } catch (Exception ignored) {
            }
            if (!moved) {
                // Teleport failed (e.g. across worlds) — drop this slime
                // and spawn a fresh one in the right world next tick,
                // instead of leaving it stranded and re-leashing it.
                removeLeadVisual(cuff.cuffed());
                return;
            }
        }

        // Only ever attach the lead while the slime is close to the
        // cuffer. Attaching past 10 blocks breaks instantly in vanilla
        // and drops a lead — every tick, if you keep re-attaching.
        if (slime instanceof io.papermc.paper.entity.Leashable leashable) {
            leashable.setLeashHolder(inRange ? cuffer : null);
        }
    }

    /** Re-adopt an untracked marked slime already sitting at the anchor. */
    private Slime adoptNearbyLeadSlime(Player cuffed, Location anchor) {
        World world = anchor.getWorld();
        if (world == null) return null;
        for (Entity entity : world.getNearbyEntities(anchor, 3, 3, 3)) {
            if (entity instanceof Slime candidate
                    && candidate.getPersistentDataContainer().has(leadMarkerKey, PersistentDataType.BYTE)
                    && !slimeToCuffed.containsKey(candidate.getUniqueId())) {
                leadSlimes.put(cuffed.getUniqueId(), candidate.getUniqueId());
                slimeToCuffed.put(candidate.getUniqueId(), cuffed.getUniqueId());
                Team team = noCollisionTeam();
                if (team != null) team.addEntry(candidate.getUniqueId().toString());
                return candidate;
            }
        }
        return null;
    }

    /** Remove untracked marked slimes near a spot, so they cannot pile up. */
    private void removeStrayLeadVisualsNear(Location anchor, double radius) {
        World world = anchor.getWorld();
        if (world == null) return;
        Set<UUID> tracked = new HashSet<>(slimeToCuffed.keySet());
        for (Entity entity : world.getNearbyEntities(anchor, radius, radius, radius)) {
            if (entity instanceof Slime stray
                    && stray.getPersistentDataContainer().has(leadMarkerKey, PersistentDataType.BYTE)
                    && !tracked.contains(stray.getUniqueId())) {
                if (stray instanceof io.papermc.paper.entity.Leashable leashable) {
                    leashable.setLeashHolder(null);
                }
                stray.remove();
            }
        }
    }

    /** One-line state for /handcuff debug. */
    public String describeLeadVisual(UUID cuffedId) {
        UUID slimeId = leadSlimes.get(cuffedId);
        if (slimeId == null) return "none tracked";
        Entity found = Bukkit.getEntity(slimeId);
        if (found == null) return "tracked but not loaded";
        if (!(found instanceof Slime)) return "tracked, wrong entity type";
        boolean leashed = found instanceof io.papermc.paper.entity.Leashable leashable && leashable.isLeashed();
        Location loc = found.getLocation();
        return "loaded at " + loc.getWorld().getName() + " " + loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ()
                + " valid=" + found.isValid() + " leashed=" + leashed;
    }

    /** How many marked lead slimes are loaded anywhere (strays included). */
    public int countMarkedLeadSlimes() {
        int count = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Slime slime : world.getEntitiesByClass(Slime.class)) {
                if (slime.getPersistentDataContainer().has(leadMarkerKey, PersistentDataType.BYTE)) count++;
            }
        }
        return count;
    }

    public void removeLeadVisual(UUID cuffedId) {
        UUID slimeId = leadSlimes.remove(cuffedId);
        if (slimeId == null) return;
        slimeToCuffed.remove(slimeId);
        try {
            Team team = noCollisionTeam();
            if (team != null) team.removeEntry(slimeId.toString());
        } catch (Exception ignored) {
        }
        Entity slime = Bukkit.getEntity(slimeId);
        if (slime != null) {
            // setLeashHolder lives on Paper's Leashable, not on Entity.
            if (slime instanceof io.papermc.paper.entity.Leashable leashable) {
                leashable.setLeashHolder(null);
            }
            slime.remove();
        }
    }

    public void removeAllLeadVisuals() {
        for (UUID cuffedId : List.copyOf(leadSlimes.keySet())) removeLeadVisual(cuffedId);
    }

    /** Remove lead slimes left behind by a crash or an earlier run. */
    public void cleanupStrayLeadVisuals() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Slime slime : world.getEntitiesByClass(Slime.class)) {
                if (slime.getPersistentDataContainer().has(leadMarkerKey, PersistentDataType.BYTE)) {
                    slime.setLeashHolder(null);
                    slime.remove();
                    removed++;
                }
            }
        }
        if (removed > 0) plugin.getLogger().info("Handcuff: removed " + removed + " leftover lead visual(s).");
    }

    // ---- Persistence (cuffs.yml) ----

    private File cuffsFile() {
        return new File(plugin.getDataFolder(), "cuffs.yml");
    }

    public void saveCuffs() {
        if (!persistCuffs) return;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            List<Map<String, Object>> list = new ArrayList<>();
            for (Cuff cuff : cuffs.values()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("cuffed", cuff.cuffed().toString());
                entry.put("cuffer", cuff.cuffer().toString());
                entry.put("since", cuff.sinceMillis());
                entry.put("lead-taken", cuff.leadTaken());
                list.add(entry);
            }
            yaml.set("cuffs", list);
            yaml.save(cuffsFile());
        } catch (IOException e) {
            plugin.getLogger().warning("Handcuff: could not save cuffs.yml: " + e.getMessage());
        }
    }

    public void loadCuffs() {
        if (!persistCuffs) return;
        File file = cuffsFile();
        if (!file.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        List<Map<?, ?>> list = yaml.getMapList("cuffs");
        int loaded = 0;
        for (Map<?, ?> entry : list) {
            try {
                UUID cuffed = UUID.fromString(String.valueOf(entry.get("cuffed")));
                UUID cuffer = UUID.fromString(String.valueOf(entry.get("cuffer")));
                long since = entry.get("since") instanceof Number n ? n.longValue() : System.currentTimeMillis();
                // Cuffs saved before lead-taking existed never paid a lead,
                // so none is returned for them.
                boolean leadTaken = entry.get("lead-taken") instanceof Boolean b && b;
                cuffs.put(cuffed, new Cuff(cuffer, cuffed, since, leadTaken));
                loaded++;
            } catch (Exception e) {
                plugin.getLogger().warning("Handcuff: ignoring bad entry in cuffs.yml: " + entry);
            }
        }
        if (loaded > 0) plugin.getLogger().info("Handcuff: restored " + loaded + " cuff(s) from cuffs.yml.");
    }
}

package dev.handcuff;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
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
 */
public class HandcuffManager {

    public enum Mode { ALL, LIST }

    public record Cuff(UUID cuffer, UUID cuffed, long sinceMillis) {}

    private final HandcuffPlugin plugin;

    private Mode cufferMode = Mode.LIST;
    private Set<UUID> cufferUuids = Set.of();
    private Mode targetMode = Mode.ALL;
    private Set<UUID> targetUuids = Set.of();

    private double followDistance = 2.0;
    private double pullDistance = 3.0;
    private double teleportDistance = 12.0;
    private boolean particles = true;
    private boolean persistCuffs = true;

    // Vanilla interaction (right-click with a lead). See HandcuffListener.
    private boolean interactionEnabled = true;
    private Material cuffItem = Material.LEAD;
    private boolean requireSneak = false;
    private boolean consumeCuffItem = false;

    /** cuffed UUID -> cuff. */
    private final Map<UUID, Cuff> cuffs = new ConcurrentHashMap<>();
    /** cuffed UUID -> walk/fly speed before cuffing, restored on release. */
    private final Map<UUID, Float> savedWalkSpeed = new HashMap<>();
    private final Map<UUID, Float> savedFlySpeed = new HashMap<>();
    /** UUIDs currently being moved by the leash tick (teleport in flight). */
    private final Map<UUID, Long> pullingUntil = new ConcurrentHashMap<>();
    /** UUIDs -> last "you are handcuffed" message, to avoid spamming chat. */
    private final Map<UUID, Long> lastFrozenMessage = new HashMap<>();
    /** UUIDs -> last "you cannot attack" message, to avoid spamming chat. */
    private final Map<UUID, Long> lastFightMessage = new HashMap<>();

    public HandcuffManager(HandcuffPlugin plugin) {
        this.plugin = plugin;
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
        particles = plugin.getConfig().getBoolean("leash.particles", true);
        persistCuffs = plugin.getConfig().getBoolean("persist-cuffs", true);
        interactionEnabled = plugin.getConfig().getBoolean("interaction.enabled", true);
        cuffItem = parseMaterial(plugin.getConfig().getString("interaction.cuff-item", "LEAD"), Material.LEAD);
        requireSneak = plugin.getConfig().getBoolean("interaction.require-sneak", false);
        consumeCuffItem = plugin.getConfig().getBoolean("interaction.consume-cuff-item", false);
        plugin.getLogger().info("Handcuff interaction: " + (interactionEnabled
                ? "right-click with " + cuffItem + (requireSneak ? " while sneaking" : "")
                + (consumeCuffItem ? " (consumed)" : "") + ", shears cut a cuff free."
                : "disabled, commands only."));
        plugin.getLogger().info("Handcuff config: cuffers=" + cufferMode
                + " (" + cufferUuids.size() + " listed), targets=" + targetMode
                + " (" + targetUuids.size() + " listed), leash follow=" + followDistance
                + " pull=" + pullDistance + " teleport=" + teleportDistance + ".");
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
    public boolean consumeCuffItem() { return consumeCuffItem; }

    /** May {@code sender} release {@code cuffed}? Original cuffer or console. */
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

    /** Cuff {@code target} to {@code cuffer}. Caller must have checked permissions/config. */
    public void cuff(Player cuffer, Player target) {
        UUID cuffedId = target.getUniqueId();
        cuffs.put(cuffedId, new Cuff(cuffer.getUniqueId(), cuffedId, System.currentTimeMillis()));
        applyFreeze(target);
        saveCuffs();
        target.sendMessage(Component.text("You have been handcuffed by " + cuffer.getName()
                + ". You cannot move — they will lead you around.", NamedTextColor.RED));
        cuffer.sendMessage(Component.text("You handcuffed " + target.getName() + ". Walk away and they will follow on the leash.",
                NamedTextColor.GREEN));
        plugin.getLogger().info(cuffer.getName() + " handcuffed " + target.getName() + ".");
    }

    /** Release {@code cuffed}. Returns false if they were not cuffed. */
    public boolean uncuff(UUID cuffedId) {
        Cuff removed = cuffs.remove(cuffedId);
        if (removed == null) return false;
        Player cuffed = Bukkit.getPlayer(cuffedId);
        if (cuffed != null) {
            removeFreeze(cuffed);
            cuffed.sendMessage(Component.text("Your handcuffs have been removed. You can move again.", NamedTextColor.GREEN));
        }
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

    /** Throttled "you cannot attack" notice for a handcuffed player trying to fight back. */
    public void notifyCantFight(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastFightMessage.get(player.getUniqueId());
        if (last != null && now - last < 2000L) return;
        lastFightMessage.put(player.getUniqueId(), now);
        player.sendActionBar(Component.text("You are handcuffed — you cannot attack.", NamedTextColor.RED));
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
            if (cuffer == null || cuffed == null) continue;
            if (!cuffer.isOnline() || !cuffed.isOnline()) continue;

            Location cufferLoc = cuffer.getLocation();
            Location cuffedLoc = cuffed.getLocation();

            if (particles) drawLeash(cufferLoc, cuffedLoc);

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
            particles = false;
            plugin.getLogger().warning("Handcuff: leash particles failed, disabling them: " + e.getMessage());
        }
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
                cuffs.put(cuffed, new Cuff(cuffer, cuffed, since));
                loaded++;
            } catch (Exception e) {
                plugin.getLogger().warning("Handcuff: ignoring bad entry in cuffs.yml: " + entry);
            }
        }
        if (loaded > 0) plugin.getLogger().info("Handcuff: restored " + loaded + " cuff(s) from cuffs.yml.");
    }
}

package dev.handcuff;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.List;

/**
 * Handcuff — Paper 26.3.
 *
 * A configured player handcuffs another player by right-clicking them
 * with a lead, just like leading a mob — no command needed
 * (/handcuff &lt;player&gt; still works as a fallback). Cuffing costs one
 * lead from the cuffer's inventory, returned on release. The cuffed
 * player cannot move (PlayerMoveEvent is frozen, teleports / portals /
 * vehicles / flight are blocked) and the cuffer leads them around like
 * on a leash: a 1-tick task pulls the cuffed player back to ~2 blocks
 * behind the cuffer whenever they drift too far. The leash is a real
 * vanilla lead rope, rendered the way BetterPlayerLeads does it (an
 * invisible slime at the cuffed player's eye, leashed to the cuffer);
 * set leash.visual to PARTICLES or NONE in config.yml to change it.
 * Right-click again with the lead to release them, or cut them free
 * with shears.
 *
 * Who can cuff / be cuffed is set in config.yml:
 *   cuffers.mode: ALL | LIST   + cuffers.players: [uuid, ...]
 *   targets.mode: ALL | LIST   + targets.players: [uuid, ...]
 */
public class HandcuffPlugin extends JavaPlugin {

    private HandcuffManager manager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        manager = new HandcuffManager(this);
        manager.loadConfig();
        manager.cleanupStrayLeadVisuals();
        manager.loadCuffs();

        // Re-apply the freeze to any cuffed players already online
        // (e.g. after a /reload) and to restored cuffs.
        getServer().getOnlinePlayers().forEach(player -> {
            if (manager.isCuffed(player.getUniqueId())) manager.applyFreeze(player);
        });

        getServer().getPluginManager().registerEvents(new HandcuffListener(manager), this);
        // Paper plugins must register commands via registerCommand, not
        // getCommand()/plugin.yml — getCommand throws during startup.
        registerCommand("handcuff", "Handcuff a player so they cannot move and follow you on a leash",
                List.of("cuff"), new HandcuffCommand(this, manager, false));
        registerCommand("unhandcuff", "Release a handcuffed player",
                List.of("uncuff"), new HandcuffCommand(this, manager, true));

        new BukkitRunnable() {
            @Override
            public void run() {
                manager.tick();
            }
        }.runTaskTimer(this, 1L, 1L);

        getLogger().info("Handcuff enabled. Cuffers: " + manager.cufferMode()
                + ", targets: " + manager.targetMode()
                + ", currently cuffed: " + manager.cuffs().size() + ".");
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.removeAllLeadVisuals();
            manager.saveCuffs();
            // If cuffs are not persisted, release everyone so nobody is
            // left frozen; if they are persisted, keep the freeze in place
            // for the next start (re-applied on join / enable).
            if (!getConfig().getBoolean("persist-cuffs", true)) {
                manager.uncuffAll();
            }
        }
        getLogger().info("Handcuff disabled.");
    }

    public HandcuffManager manager() {
        return manager;
    }
}

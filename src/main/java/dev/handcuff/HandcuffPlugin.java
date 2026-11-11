package dev.handcuff;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.List;

// Handcuff: right-click a player with a lead to cuff them, like leading a
// mob. The cuffed player cannot move, fight, or interact, and a 1-tick task
// pulls them along behind the cuffer like on a leash. Right-click again to
// release, or cut them free with shears. /handcuff <player> works as a
// fallback. Who can cuff / be cuffed is set in config.yml.
public class HandcuffPlugin extends JavaPlugin {

    private HandcuffManager manager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        manager = new HandcuffManager(this);
        manager.loadConfig();
        manager.loadCuffs();

        // Re-apply the freeze to any cuffed players already online
        // (e.g. after a /reload) and to restored cuffs.
        getServer().getOnlinePlayers().forEach(player -> {
            if (manager.isCuffed(player.getUniqueId())) manager.applyFreeze(player);
        });

        getServer().getPluginManager().registerEvents(new HandcuffListener(manager), this);
        // Paper plugins must register commands via registerCommand, not
        // getCommand()/plugin.yml. getCommand throws during startup.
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

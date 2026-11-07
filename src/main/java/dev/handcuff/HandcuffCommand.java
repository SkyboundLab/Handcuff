package dev.handcuff;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * /handcuff and /unhandcuff — Paper Brigadier commands (BasicCommand).
 * Paper plugins cannot use getCommand()/plugin.yml commands; they must
 * register via JavaPlugin#registerCommand with a BasicCommand.
 *
 * /handcuff <player>   cuff a player
 * /handcuff list       list current cuffs
 * /handcuff reload     reload config.yml (handcuff.admin)
 * /handcuff uuid <player>  show a player's UUID, for filling in config.yml
 * /unhandcuff <player> release a player
 *
 * Who may cuff is decided by config.yml (cuffers mode ALL/LIST), not just
 * by permission: handcuff.use (default: everyone) is also required.
 * Uncuffing is allowed for the original cuffer, console, or handcuff.admin.
 */
public class HandcuffCommand implements BasicCommand {

    private final HandcuffPlugin plugin;
    private final HandcuffManager manager;
    private final boolean uncuffCommand;

    public HandcuffCommand(HandcuffPlugin plugin, HandcuffManager manager, boolean uncuffCommand) {
        this.plugin = plugin;
        this.manager = manager;
        this.uncuffCommand = uncuffCommand;
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (uncuffCommand) {
            executeUncuff(sender, args);
            return;
        }
        if (args.length == 0) {
            sendUsage(sender);
            return;
        }
        switch (args[0].toLowerCase()) {
            case "list" -> sendList(sender);
            case "debug" -> {
                if (!sender.hasPermission("handcuff.admin")) {
                    sender.sendMessage(Component.text("You don't have permission to debug Handcuff.", NamedTextColor.RED));
                    return;
                }
                sendDebug(sender);
            }
            case "reload" -> {
                if (!sender.hasPermission("handcuff.admin")) {
                    sender.sendMessage(Component.text("You don't have permission to reload Handcuff.", NamedTextColor.RED));
                    return;
                }
                manager.loadConfig();
                sender.sendMessage(Component.text("Handcuff config reloaded. Cuffers: " + manager.cufferMode()
                        + " (" + manager.cufferUuids().size() + " listed), targets: " + manager.targetMode()
                        + " (" + manager.targetUuids().size() + " listed).", NamedTextColor.GREEN));
            }
            case "uuid" -> {
                if (args.length < 2) {
                    sender.sendMessage(Component.text("Usage: /handcuff uuid <player>", NamedTextColor.YELLOW));
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage(Component.text("Player '" + args[1] + "' is not online.", NamedTextColor.RED));
                    return;
                }
                sender.sendMessage(Component.text(target.getName() + "'s UUID: " + target.getUniqueId(), NamedTextColor.AQUA));
            }
            case "help" -> sendUsage(sender);
            default -> executeCuff(sender, args[0]);
        }
    }

    private void executeCuff(CommandSender sender, String targetName) {
        // A denied cuff attempt fails silently — no message.
        if (!sender.hasPermission("handcuff.use")) {
            return;
        }
        Player cuffer = sender instanceof Player p ? p : null;
        if (cuffer != null && !manager.canCuff(cuffer.getUniqueId())) {
            return;
        }
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            sender.sendMessage(Component.text("Player '" + targetName + "' is not online.", NamedTextColor.RED));
            return;
        }
        if (cuffer != null && target.getUniqueId().equals(cuffer.getUniqueId())) {
            sender.sendMessage(Component.text("You cannot handcuff yourself.", NamedTextColor.RED));
            return;
        }
        if (!manager.canBeCuffed(target.getUniqueId())) {
            return;
        }
        if (manager.isCuffed(target.getUniqueId())) {
            HandcuffManager.Cuff existing = manager.cuffOf(target.getUniqueId());
            sender.sendMessage(Component.text(target.getName() + " is already handcuffed by "
                    + manager.nameOf(existing.cuffer()) + ".", NamedTextColor.YELLOW));
            return;
        }
        if (cuffer == null) {
            // Console cuffing: no player to be the cuffer, so the console
            // acts as cuffer — but the leash needs a player to follow.
            // Cuff them frozen in place; an admin can uncuff with /unhandcuff.
            // To keep the leash meaningful, require a player cuffer instead.
            sender.sendMessage(Component.text("Console cannot be a cuffer (the leash needs a player to follow). "
                    + "Cuff from in game, or use /handcuff from a player account.", NamedTextColor.RED));
            return;
        }
        // Cuffing costs one lead from the inventory; without one it
        // fails silently, like a denied cuff.
        manager.cuff(cuffer, target);
    }

    private void executeUncuff(CommandSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(Component.text("Usage: /unhandcuff <player>", NamedTextColor.YELLOW));
            return;
        }
        if (!sender.hasPermission("handcuff.use")) {
            sender.sendMessage(Component.text("You don't have permission to unhandcuff players.", NamedTextColor.RED));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            // Allow uncuffing an offline player by name via their offline UUID.
            @SuppressWarnings("deprecation")
            org.bukkit.OfflinePlayer offline = Bukkit.getOfflinePlayer(args[0]);
            if (offline.getUniqueId() == null || !manager.isCuffed(offline.getUniqueId())) {
                sender.sendMessage(Component.text("Player '" + args[0] + "' is not online and is not cuffed.", NamedTextColor.RED));
                return;
            }
            if (!canUncuff(sender, offline.getUniqueId())) {
                sender.sendMessage(Component.text("Only the player who cuffed them, or an admin, can release them.", NamedTextColor.RED));
                return;
            }
            manager.uncuff(offline.getUniqueId());
            sender.sendMessage(Component.text(offline.getName() + " has been unhandcuffed.", NamedTextColor.GREEN));
            return;
        }
        if (!manager.isCuffed(target.getUniqueId())) {
            sender.sendMessage(Component.text(target.getName() + " is not handcuffed.", NamedTextColor.YELLOW));
            return;
        }
        if (!canUncuff(sender, target.getUniqueId())) {
            sender.sendMessage(Component.text("Only " + manager.nameOf(manager.cuffOf(target.getUniqueId()).cuffer())
                    + ", or an admin, can release " + target.getName() + ".", NamedTextColor.RED));
            return;
        }
        manager.uncuff(target.getUniqueId());
        sender.sendMessage(Component.text(target.getName() + " has been unhandcuffed.", NamedTextColor.GREEN));
    }

    private boolean canUncuff(CommandSender sender, java.util.UUID cuffed) {
        return manager.canUncuff(sender, cuffed);
    }

    private void sendDebug(CommandSender sender) {
        var cuffs = manager.cuffs();
        sender.sendMessage(Component.text("Handcuff debug: " + cuffs.size() + " cuff(s), visual=" + manager.visual()
                + ", marked lead slimes loaded: " + manager.countMarkedLeadSlimes(), NamedTextColor.AQUA));
        for (HandcuffManager.Cuff cuff : cuffs.values()) {
            Player cuffed = Bukkit.getPlayer(cuff.cuffed());
            Player cuffer = Bukkit.getPlayer(cuff.cuffer());
            String where = cuffed != null && cuffer != null
                    ? "distance " + String.format("%.1f", cuffed.getLocation().distance(cuffer.getLocation()))
                    : "offline";
            sender.sendMessage(Component.text("  " + manager.nameOf(cuff.cuffed()) + " <- "
                    + manager.nameOf(cuff.cuffer()) + " | " + where
                    + " | lead slime: " + manager.describeLeadVisual(cuff.cuffed()), NamedTextColor.GRAY));
        }
    }

    private void sendList(CommandSender sender) {
        var cuffs = manager.cuffs();
        if (cuffs.isEmpty()) {
            sender.sendMessage(Component.text("Nobody is handcuffed right now.", NamedTextColor.YELLOW));
            return;
        }
        sender.sendMessage(Component.text("Handcuffed players (" + cuffs.size() + "):", NamedTextColor.AQUA));
        for (HandcuffManager.Cuff cuff : cuffs.values()) {
            Player cuffed = Bukkit.getPlayer(cuff.cuffed());
            String where = cuffed != null
                    ? cuffed.getWorld().getName() + " (" + cuffed.getLocation().getBlockX()
                    + ", " + cuffed.getLocation().getBlockY() + ", " + cuffed.getLocation().getBlockZ() + ")"
                    : "offline";
            sender.sendMessage(Component.text("  " + manager.nameOf(cuff.cuffed()) + " — cuffed by "
                    + manager.nameOf(cuff.cuffer()) + " — " + where, NamedTextColor.GRAY));
        }
    }

    private void sendUsage(CommandSender sender) {
        sender.sendMessage(Component.text("Handcuff — no command needed: right-click a player with a lead to cuff them, right-click again to release, or cut them free with shears.", NamedTextColor.AQUA));
        sender.sendMessage(Component.text("  Commands (fallback): /handcuff <player>  /unhandcuff <player>  /handcuff list  /handcuff reload  /handcuff uuid <player>  /handcuff debug", NamedTextColor.GRAY));
        sender.sendMessage(Component.text("  Who can cuff is set in config.yml (cuffers mode ALL or a UUID list).", NamedTextColor.GRAY));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (uncuffCommand) {
            return playerSuggestions(args);
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            List<String> out = new ArrayList<>();
            for (String s : List.of("list", "reload", "uuid", "help", "debug")) {
                if (s.startsWith(prefix)) out.add(s);
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase().startsWith(prefix)) out.add(p.getName());
            }
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("uuid")) {
            return playerSuggestions(new String[]{args[1]});
        }
        return List.of();
    }

    private Collection<String> playerSuggestions(String[] args) {
        String prefix = args.length == 0 ? "" : args[0].toLowerCase();
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().toLowerCase().startsWith(prefix)) out.add(p.getName());
        }
        return out;
    }
}

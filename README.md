# Handcuff

Cuff another player with a lead. They cannot move and trail behind you until you let them go. Paper 26.3.

Hold a lead and right-click a player to cuff them. Right-click again with the lead to release, or with shears to cut them free. Shears lose 1 durability. A refused cuff fails silently. While cuffed, a player cannot move, teleport, fight or use the world.

## Commands

Fallbacks for when you would rather not use a lead:

- `/cuff <player>` and `/uncuff <player>`
- `/handcuff list` shows everyone who is cuffed
- `/handcuff reload` reloads the config (admin)
- `/handcuff uuid <player>` prints a UUID for the config

Only the cuffer, the console or an admin can release a cuffed player. Cuffs survive a relog, and with `persist-cuffs: true` a restart.

## Config

`plugins/Handcuff/config.yml` decides who may cuff and who may be cuffed, the cuff item, sneak and consume rules, leash distances, particles and persistence. With the default `cuffers.mode: LIST` and an empty list, nobody can cuff anyone until you add a UUID.

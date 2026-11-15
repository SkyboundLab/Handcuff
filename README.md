# Handcuff

Handcuff another player with a lead. They cannot move and trail behind you on a leash until you let them go. Built for Paper 26.3.

## Use

Hold a lead and right-click a player to cuff them. Right-click them again with the lead to release them, or right-click with shears to cut them free. Shears lose 1 durability, the same as in vanilla.

A refused cuff fails silently, with no message.

While cuffed, a player cannot move, teleport, fight or interact with the world.

## Commands

These are a fallback for when you do not want to use a lead:

- `/handcuff <player>`, alias `/cuff`: cuff a player.
- `/unhandcuff <player>`, alias `/uncuff`: release a player.
- `/handcuff list`: list everyone who is cuffed.
- `/handcuff reload`: reload the config.
- `/handcuff uuid <player>`: print a player's UUID for the config.

Only the player who did the cuffing, the console, or someone with `handcuff.admin` can release a cuffed player.

## Install

Put the jar in `plugins/` and restart the server. Edit `plugins/Handcuff/config.yml`, then run `/handcuff reload` in game.

## Config

```yaml
cuffers:
  mode: LIST        # ALL = anyone may cuff, LIST = only the UUIDs below
  players: []
targets:
  mode: ALL         # ALL = anyone may be cuffed, LIST = only the UUIDs below
  players: []
interaction:
  enabled: true
  cuff-item: LEAD   # NONE = empty hand
  require-sneak: false
  consume-cuff-item: false
leash:
  follow-distance: 2.0     # how far behind the cuffer the cuffed player trails
  pull-distance: 3.0       # beyond this they are pulled back
  teleport-distance: 12.0  # beyond this they snap straight to the cuffer
  particles: true
persist-cuffs: true        # cuffs survive a restart (saved to cuffs.yml)
```

The default config blocks cuffing: `cuffers.mode: LIST` with an empty list means nobody can cuff anyone until you add a UUID or set the mode to `ALL`. Get a UUID in game with `/handcuff uuid <player>`.

A cuff survives the cuffed player or the cuffer logging out. With `persist-cuffs: true` it also survives a server restart.

## Permissions

- `handcuff.use` (everyone by default): cuff and uncuff. The config lists are the real gate.
- `handcuff.admin` (op by default): uncuff anyone and reload the config.

## Build

Run `mvn package`. It builds against Paper 26.3 with Java 25.

# Handcuff

Handcuff another player with a lead. They cannot move and trail behind you on a leash until you let them go. Paper 26.3.

## Use

Hold a lead and right-click a player to cuff them. Right-click them again with the lead to release, or right-click with shears to cut them free (shears lose 1 durability, as in vanilla).

Fallback commands: `/handcuff <player>` (`/cuff`), `/unhandcuff <player>` (`/uncuff`), `/handcuff list`, `/handcuff reload`, `/handcuff uuid <player>`. Only the original cuffer, console, or `handcuff.admin` can release someone.

A denied cuff attempt fails silently, just like right-clicking a player with a lead does nothing in vanilla.

While cuffed a player cannot move, teleport, fight, or interact with the world.

## Install

Drop the jar in `plugins/`, restart, edit `plugins/Handcuff/config.yml`, then `/handcuff reload` in game.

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

Default is safe: with `cuffers.mode: LIST` and an empty list, nobody can cuff anyone until you add a UUID (get one in game with `/handcuff uuid <player>`) or set the mode to `ALL`. Cuffs survive the cuffed or the cuffer logging out, and with `persist-cuffs: true` a server restart.

Permissions: `handcuff.use` (default: everyone; the config lists are the real gate), `handcuff.admin` (default: op).

## Build

`mvn package` (Paper 26.3, Java 25).

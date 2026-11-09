# Handcuff — Paper 26.3 plugin

Lets a configured player handcuff another player. The cuffed player
cannot move, and the cuffer leads them around like on a leash.

Built 2026-11-07 against Paper API `26.3.build.244-stable`, Java 25.
Jar: `target/handcuff-1.1.0.jar`

## How to use — no commands needed

It works like vanilla Minecraft, with the lead — the item for leading
things around:

1. Hold a **lead** and **right-click a player** to handcuff them.
2. Walk away — they trail ~2 blocks behind you on the leash.
3. **Right-click them again with the lead** to release them, or
   **right-click them with shears** to cut them free (shears take
   1 durability, as in vanilla).

Commands are only a fallback: `/handcuff <player>` (`/cuff`),
`/unhandcuff <player>` (`/uncuff`), `/handcuff list`, `/handcuff reload`,
`/handcuff uuid <player>`. Only the original cuffer, console, or
`handcuff.admin` can release someone.

If someone tries to cuff a player they are not allowed to cuff
(not in `cuffers`, no `handcuff.use` permission, or the target is not
in `targets`), it fails silently — no message, just like right-clicking
a player with a lead does nothing in vanilla.

## Install

Drop the jar in `plugins/`, restart. Edit
`plugins/Handcuff/config.yml`, then `/handcuff reload` in game (or restart).

## Config (`config.yml`)

```yaml
cuffers:
  mode: LIST        # ALL = everyone may cuff, LIST = only the UUIDs below
  players: []       # e.g. - "123e4567-e89b-12d3-a456-426614174000"
targets:
  mode: ALL         # ALL = anyone may be cuffed, LIST = only the UUIDs below
  players: []
interaction:
  enabled: true
  cuff-item: LEAD   # item to hold to cuff; NONE = empty hand
  require-sneak: false  # true = must sneak while right-clicking to cuff
  consume-cuff-item: false  # true = cuffing uses up one lead
leash:
  follow-distance: 2.0    # how far behind the cuffer the cuffed player trails
  pull-distance: 3.0      # beyond this, the cuffed player is pulled back
  teleport-distance: 12.0 # beyond this, snapped straight to the cuffer
  particles: true
persist-cuffs: true       # cuffs survive restart (saved to cuffs.yml)
```

Default is deliberately safe: `cuffers.mode: LIST` with an empty list, so
nobody can cuff anyone until you add a UUID (or set it to `ALL`).
Get a player's UUID in game with `/handcuff uuid <player>`.
No custom items, no resource pack, nothing to craft — just a lead.

Permissions: `handcuff.use` (default: everyone — the config lists are the
real gate), `handcuff.admin` (default: op).

## How it works

- Cuffed: `PlayerMoveEvent` is frozen (looking around still works),
  walk/fly speed set to 0, flight/gliding/vehicles/portals/teleports
  (ender pearl, chorus, `/tp`, …) are all blocked. Cuffed players cannot
  fight back: any damage they deal (melee, bow, projectiles, TNT, potions,
  fire) is cancelled, bows/projectiles cannot fire, and world use (place/
  break blocks, buckets, block interaction) is blocked while cuffed.
- Leash: a 1-tick task pulls the cuffed player to ~2 blocks behind the
  cuffer once they are >3 blocks away, and teleports them to the cuffer
  past 12 blocks or across worlds/dimensions. Faint grey particles draw
  the leash line.
- A cuff survives the cuffed or the cuffer logging out, and (if
  `persist-cuffs: true`) a server restart. It is saved to `cuffs.yml`.

## Verified

- v1.0.0 (2026-11-07): `mvn package` — BUILD SUCCESS, Paper 26.3-244.
  Live on Paper 26.3-244 (test server, port 25562): plugin enables
  cleanly, config parses (bad UUID warned + ignored, `cuffers=ALL`,
  `targets=LIST` applied), `/handcuff list|reload|help` and offline-player
  errors all work from console, no errors from the 1-tick leash task
  over several minutes, clean shutdown (`Handcuff disabled`).
- v1.1.0: lead right-click cuff/uncuff + shears to cut free added.
  Compile + enable re-verified on the same test server.
- NOT live-tested with two real players — no 26.3 bot exists here
  (mineflayer tops out at 26.1), so the actual cuff + walk-away leash
  still needs a 2-player test on your server:
  1. Add your UUID under `cuffers.players`, `/handcuff reload`.
  2. Hold a lead, right-click a friend — they should not be able to
     walk, jump, or teleport away.
  3. Walk away — they should trail ~2 blocks behind you; teleport far
     away (or to another dimension) and they should snap to you.
  4. Right-click them again with the lead (or with shears) — they can
     move again.

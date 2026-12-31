# Cleanup

Cleanup removes things that pile up: dropped items, experience orbs, arrows, common monsters, and empty boats and minecarts. It only happens when someone asks for it, looks at a preview and confirms. Nothing is ever removed automatically in this version.

Removed things are gone for good. Keep backups of your world.

## How it works

```
/medic clear preview items dimension minecraft:overworld
/medic clear confirm k3m9wx2a
```

1. The preview looks at the loaded chunks and lists what it would remove. It says how many, what kind, and why other things are kept. It changes nothing.
2. It ends with a code. The code works once, for the person who asked, for 30 seconds by default.
3. After the confirmation, the intent is written to the audit log. Only when it is safely on disk does the cleanup start.
4. Each entity is looked up and checked again right before it is removed. Anything that changed, moved out of the area, unloaded or became protected since the preview is skipped. Nothing new is added.
5. The result is written to the audit log, and players get a short message without names or places.

Things disappear without drops, experience or a death. Slimes don't split. No chunk is loaded for any of this.

`/medic clear cancel <id>` stops a cleanup before the next entity. What is gone by then stays gone. A reload of the config, leaving the server or losing the permission stops it too.

## What to clean

| Category | What it can remove |
|---|---|
| `items` | Dropped items |
| `xp` | Experience orbs |
| `projectiles` | Plain arrows that have been in the ground for 10 seconds |
| `mobs` | Zombies, husks, drowned, creepers, spiders, cave spiders, slimes, magma cubes, silverfish, endermites, phantoms, endermen, blazes, ghasts and bats |
| `vehicles` | Boats and minecarts without chests or other parts |
| `entities` | All of the above |

## Where

| Area | |
|---|---|
| `radius <dimension> <x> <y> <z> <r>` | A ball of up to 128 blocks around a position. `~ ~ ~` is where you stand |
| `chunk <dimension> <chunkX> <chunkZ>` | One chunk |
| `dimension <dimension>` | All loaded chunks of one dimension |

There is no way to clean all dimensions at once.

## Filters

Filters go at the end and can be combined. They only take things out.

| Filter | |
|---|---|
| `type=minecraft:zombie` | Only this entity type |
| `namespace=minecraft` | Only IDs from this namespace |
| `item=minecraft:cobblestone` | Only this item. For `items` |
| `exclude=minecraft:diamond` | Leave this item or entity type alone. Can be used up to 8 times |
| `min_age=600` | Only things at least this many seconds old. Monsters and vehicles have no reliable age, so this leaves them out |
| `max=50` | At most this many |

IDs must exist and match exactly. Selectors, wildcards and NBT aren't supported.

Ages count ticks in which the entity was active, shown as seconds at 20 TPS. While the server lags or nobody is near, things age more slowly than a clock would say.

## What is never removed

`/medic protect list` shows this for your server.

- Players and fake players, villagers, traders, bosses, armor stands, frames and displays
- Farm animals, pets, fish, golems and any other type that isn't in the table above
- Everything from mods: entities, and dropped items too
- Anything riding or being ridden, tamed or on a leash
- Monsters that wear, hold or carry something. Skeletons always do, so they are never removed
- Charged creepers
- Items that a player dropped or left behind on death, and items meant for someone
- Items with extra data such as names, enchantments, damage or contents, and items with a colored name
- Arrows shot by someone, tipped arrows, tridents and spectral arrows
- Anything set up by a command, datapack or mod: tags, teams, extra data, or being invulnerable, silent, glowing, frozen or floating

The config protects more. All of it can be extended, and the first two can be turned off:

| Setting under `[remediation.protection]` | Keeps |
|---|---|
| `protect_named` | Anything with a custom name |
| `protect_persistent` | Monsters that never despawn |
| `minimum_item_age_seconds` | Items and orbs younger than this |
| `minimum_player_distance_blocks` | Everything this close to a player, including you. 0 turns it off |
| `protected_entity_types`, `protected_item_ids`, `protected_namespaces`, `protected_tags` | What you list |
| `protected_zones` | Everything between two corners, at any height |

If the game doesn't tell enough to be sure, the entity stays. There is no command to override a protection.

## Limits

By default one cleanup removes up to 1,000 entities, 100 per tick, and all cleanups together up to 2,000 per hour. A restart doesn't reset the hour. `/medic limits` shows the current state.

Cleanup shares the time budget of all optional work. While ticks are slower than `critical_mspt`, it waits, and it gives up after `diagnostics.maximum_duration_seconds`.

## Emergency stop

`/medic emergency stop` ends everything that is running or waiting. Nothing can be removed until someone at level 4 uses `/medic emergency resume`, also after a restart. Resuming checks the audit log first. It doesn't start anything again.

Server Medic turns this stop on by itself if the audit log is damaged or missing. Monitoring goes on as usual.

## Audit log

`/medic remediate history` lists what was done. On the console and in chat you see who, what and how much. Hover over a line for the rest.

The log is in `<world>/servermedic/audit`, one JSON object per line. An operation has an `intent` line and an `outcome` line. They hold the time, who confirmed it, the area, filters, limits, counts, reasons and how the server was doing. They have no list of the removed entities and no item contents. Refused confirmations and the emergency stop are recorded too.

Players are recorded by their ID. The area can include coordinates. Keep that in mind before you share these files.

Old files are deleted once there are more than `storage.audit_maximum_records` lines or they are older than `storage.audit_retention_days`. A whole file goes at once, so a little less than the maximum may be left, and lines can stay up to a tenth longer than the days you set.

If the server crashes during a cleanup, the next start marks it as interrupted. How much it had removed isn't known then. It isn't repeated, and the whole amount counts towards the hour.

If the log can't be written, for example because the disk is full, nothing is removed.

A small file next to it, `remediation.json`, remembers the emergency stop.

## Force-loaded chunks

`/medic chunks unforce preview <dimension> <chunkX> <chunkZ>` offers to take back what `/forceload` did. Confirm with `/medic remediate confirm <code>`. The game then unloads the chunk once nothing else needs it, and machines there stop.

A mod can use the same registration, and there is no way to tell. Chunks that mods or players keep loaded in other ways can't be released.

## Saving the world

`/medic save preview` offers the same as `/save-all`. The server may freeze for a moment. It is possible every five minutes and refused while saving is turned off, which is what backup tools do. It doesn't cure lag.

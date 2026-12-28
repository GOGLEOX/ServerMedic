# Scans

`/medic diagnose` counts the entities and block entities in every loaded chunk. Block entities are blocks with extra data, such as chests, furnaces and most machines.

A scan only looks at chunks that are fully loaded when it starts. It never loads a chunk or keeps one loaded, and it doesn't look inside inventories.

## What you get

| Line or list | Meaning |
|---|---|
| Chunks read | How much of the loaded world was covered |
| Entities | All of them, and how many are in active chunks. Outside those they stand still and cost little |
| `entities`, `blocks` | Every type, most common first |
| `mods` | Counts by the part of the ID before the colon, which is usually the mod |
| `crowded` | The chunks with the most entities |
| `machines` | The chunks with the most block entities |

A high count may play a part in lag, but it doesn't prove it. A hundred idle armor stands can cost less than one busy machine. Use a profiler if you need to know what takes the time.

The game goes on during a scan. Things move, appear and disappear, so the counts aren't from one exact moment. An entity that moves to another chunk is still counted once. A mob killed in a chunk that is loaded but not active stays there until the chunk wakes up. It is counted, while `@e` leaves it out.

## Complete or not

A scan says if it isn't complete, and why:

- the time limit was reached, or the server was too busy to finish in time
- chunks were unloaded before they could be read
- there were too many types or entities to keep apart
- somebody cancelled it, or the config was reloaded

What was read until then is kept and shown.

## How it stays light

One scan runs at a time. It works within `optional_tick_budget_ms` per tick and stops for that tick once the time is used up. A crowded chunk is read over several ticks. On a slow server a scan uses a quarter of the budget, so it takes longer.

While ticks are slower than `critical_mspt`, a scan waits like all other optional work. If that lasts until the time limit, it gives up and keeps what it has read. Try again when the server has calmed down a little, or use a profiler.

The last five scans are kept until the server stops.

## One chunk

`/medic inspect <dimension> <chunkX> <chunkZ>` lists what is in a chunk. The numbers are chunk coordinates, which are block coordinates divided by 16 and rounded down. A chunk that isn't loaded is refused.

`/medic teleport` takes you to solid ground in a loaded chunk, with air to stand in, inside the world border. If there is no such place, you stay where you are. Turn it off with `allow_teleport = false`.

## Force-loaded chunks

`/medic chunks forced` lists chunks registered with `/forceload` or through Forge. Forge keeps the mod's name to itself, so Server Medic can only say whether a block or an entity holds the chunk. Mods can also keep chunks loaded in ways that aren't registered. Those don't show up.

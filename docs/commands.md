# Commands and permissions

| Command | What it does | Permission |
|---|---|---|
| `/medic` | Status, TPS, tick time, memory, CPU, garbage collection, loaded chunks and entities, players and uptime | `servermedic.view` |
| `/medic history [1m\|5m\|15m\|60m]` | Trend over that time, 15 minutes if you don't pick one | `servermedic.view` |
| `/medic dimensions [page]` | Loaded chunks, entities and force-loaded chunks per dimension, 10 to a page | `servermedic.view` |
| `/medic incidents [page]` | Past and current incidents, newest first | `servermedic.view` |
| `/medic incident <id>` | Everything recorded about one incident | `servermedic.view` |
| `/medic alerts [on\|off]` | Your own alert settings | `servermedic.alerts` |
| `/medic alerts severity <warning\|critical>` | The lowest severity you hear about | `servermedic.alerts` |
| `/medic alerts ack <id\|all>` | Marks incidents as seen, for you only | `servermedic.alerts` |
| `/medic findings` | What stands out right now, most important first | `servermedic.diagnose` |
| `/medic findings <name>` | The numbers behind one finding and what to do next | `servermedic.diagnose` |
| `/medic profiler` | Whether spark is installed and which of its commands help | `servermedic.diagnose` |
| `/medic diagnose` | Counts what is in all loaded chunks | `servermedic.diagnose` |
| `/medic diagnose dimension <dimension>` | The same for one dimension | `servermedic.diagnose` |
| `/medic diagnose status [id]` | Progress or result of a scan, the newest if you don't pick one | `servermedic.diagnose` |
| `/medic diagnose cancel <id>` | Stops a scan | `servermedic.diagnose` |
| `/medic diagnose show <id> <list> [page]` | One list from a scan: `entities`, `blocks`, `mods`, `crowded` or `machines` | `servermedic.diagnose` |
| `/medic entities [dimension]` | Entity types from the last scan | `servermedic.view` |
| `/medic inspect <dimension> <chunkX> <chunkZ>` | Everything in one loaded chunk | `servermedic.diagnose` |
| `/medic teleport <dimension> <chunkX> <chunkZ>` | Moves you to a safe spot in a loaded chunk | `servermedic.teleport` |
| `/medic chunks forced [dimension] [page]` | Chunks kept loaded on purpose | `servermedic.diagnose` |
| `/medic chunks unforce preview <dimension> <chunkX> <chunkZ>` | Offers to take back a `/forceload` | `servermedic.configure` |
| `/medic clear preview <category> <area> [filters]` | Shows what a cleanup would remove, see [cleanup.md](cleanup.md) | `servermedic.remediate` |
| `/medic clear confirm <code>` | Removes what the preview listed | `servermedic.remediate` |
| `/medic clear cancel <id>` | Drops a preview or stops a cleanup | `servermedic.remediate` |
| `/medic remediate` | State of cleanup, your preview and the last result | `servermedic.remediate` |
| `/medic remediate recommend` | Cleanups that look worth a preview after a scan | `servermedic.remediate` |
| `/medic remediate confirm <code>` | Confirms releasing a chunk or saving the world | `servermedic.configure` |
| `/medic remediate history [page]` | What was done, by whom and with what result | `servermedic.audit` |
| `/medic protect list` | What cleanup never removes | `servermedic.remediate` |
| `/medic limits` | How much Server Medic may do | `servermedic.view` |
| `/medic save preview` | Offers to save the world | `servermedic.configure` |
| `/medic emergency stop` | Ends every cleanup and blocks new ones | `servermedic.emergency` |
| `/medic emergency resume` | Allows cleanup again | `servermedic.configure` |
| `/medic report` | Saves a health report in the world folder | `servermedic.report` |
| `/medic report incident <id>` | Saves a report about one incident | `servermedic.report` |
| `/medic report diagnostic <id> [coordinates]` | Saves a scan, with chunk coordinates only if you ask | `servermedic.report` |
| `/medic live [on\|off]` | A live display above your hotbar. Without on or off, it switches | `servermedic.view` |
| `/medic overhead` | Server Medic's own time, memory, work queue and failures | `servermedic.view` |
| `/medic reload` | Reads the config file again | `servermedic.configure` |
| `/medic help` | The commands you can use | `servermedic.view` |

In chat you can hover over most lines for an explanation and click commands to run them. Anything that changes something is only typed for you, so a stray click can't run it. The console and RCON get the same text without the links.

RCON only hears replies sent right away, so it won't show whether a reload worked. Check the server log for `config_reload`. The same goes for `/medic report`, which logs `report_written`, and for scans, which log `scan_ended`. Use `/medic diagnose status` to see a result over RCON. For cleanup, `/medic remediate` shows your preview with its code, and later the result.

Anyone without permission gets the normal "Unknown or incomplete command" message and doesn't see `/medic` in tab completion.

The numbers are explained in [monitoring.md](monitoring.md), incidents and alerts in [incidents.md](incidents.md), scans in [diagnostics.md](diagnostics.md), findings and spark in [findings.md](findings.md), cleanup in [cleanup.md](cleanup.md).

## Permission levels

Each action uses a vanilla operator level from the `[permissions]` part of the config.

| Permission | Setting | Default | Sensitive | Used by |
|---|---|---|---|---|
| `servermedic.view` | `view_level` | 2 | | Health, history, dimensions, entities, incidents, live display, overhead, limits, help |
| `servermedic.alerts` | `alert_level` | 2 | | `/medic alerts`, alerts and join summaries |
| `servermedic.diagnose` | `diagnose_level` | 3 | | `/medic diagnose`, `/medic inspect`, `/medic chunks`, `/medic findings`, `/medic profiler` |
| `servermedic.teleport` | `teleport_level` | 3 | | `/medic teleport` |
| `servermedic.report` | `report_level` | 3 | | `/medic report` |
| `servermedic.audit` | `audit_level` | 3 | | `/medic remediate history` |
| `servermedic.remediate` | `remediate_level` | 3 | Yes | `/medic clear`, `/medic remediate`, `/medic protect list` |
| `servermedic.emergency` | `remediate_level` | 3 | Yes | `/medic emergency stop` |
| `servermedic.configure` | `configure_level` | 4 | Yes | `/medic reload`, `/medic save`, `/medic chunks unforce`, `/medic emergency resume` |
| `servermedic.override` | `override_protection_level` | 4 | Yes | Nothing. Protections can't be overridden |

## LuckPerms and other permission mods

Server Medic uses Forge's permission system, so LuckPerms works without extra setup. For example:

```
lp user <name> permission set servermedic.view true
```

- If a permission isn't set, the operator level decides.
- Denying a permission always wins, even over an operator.
- Allowing a permission works without operator status, except for the sensitive ones. Those need the operator level as well, so a mistake in LuckPerms can't hand them out.
- If the permission mod fails, sensitive actions are refused and the operator level decides the rest.
- The console and RCON don't go through the permission mod.

Set `luckperms_enabled = false` to use operator levels only.

## Who counts as what

- The console and RCON run at level 4.
- A player never gets more than their own operator level, even through a sign or `/execute as`.
- Command blocks, fake players and other entities can view information if their level allows it. They can't use sensitive actions, whatever their level.
- Datapack functions run at the server's `function-permission-level`, which is 2 by default.

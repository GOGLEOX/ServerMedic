# Server Medic

A server-side performance mod for Minecraft Forge. Type `/medic` to see how your server is doing: TPS, tick time, memory, CPU, and loaded chunks and entities. When the server lags, admins get a message in chat, and you can look up later when it happened and how bad it was.

When something piles up, it finds the place and can clean up, but only after showing you what would go.

Players don't need to install anything. There is no release to download yet.

## Requirements

- Minecraft 1.20.1
- Forge 47.4.32 or newer in the 47.x line
- Java 17

LuckPerms works but is optional. Made for dedicated servers, not tested in single-player.

## Installing

Put the jar in the server's `mods` folder and start the server. It creates `world/serverconfig/servermedic-server.toml` on first start. Leave it off the clients.

## Commands

| Command | What it does | Default access |
|---|---|---|
| `/medic` | Shows server health | Operator level 2 |
| `/medic history` | Shows the trend over 1, 5, 15 or 60 minutes | Operator level 2 |
| `/medic dimensions` | Shows loaded chunks and entities per dimension | Operator level 2 |
| `/medic incidents` | Lists past and current trouble | Operator level 2 |
| `/medic alerts` | Shows and changes your own alert settings | Operator level 2 |
| `/medic findings` | Says what stands out and what to do next | Operator level 3 |
| `/medic diagnose` | Counts what is in the loaded chunks and lists the fullest ones | Operator level 3 |
| `/medic inspect` | Shows what is in one chunk | Operator level 3 |
| `/medic teleport` | Takes you to a safe spot in a loaded chunk | Operator level 3 |
| `/medic report` | Saves a report you can share | Operator level 3 |
| `/medic live` | Turns a live display above your hotbar on or off | Operator level 2 |
| `/medic overhead` | Shows what Server Medic itself costs | Operator level 2 |
| `/medic clear preview` | Shows what a cleanup would remove, and gives you a code to confirm it | Operator level 3 |
| `/medic remediate` | Shows the state of cleanup and what was done | Operator level 3 |
| `/medic emergency stop` | Stops every cleanup until an owner allows it again | Operator level 3 |
| `/medic reload` | Reads the config again | Operator level 4 |
| `/medic help` | Lists the commands you can use | Operator level 2 |

More: [commands and permissions](docs/commands.md), [what the numbers mean](docs/monitoring.md), [incidents, alerts and reports](docs/incidents.md), [scans](docs/diagnostics.md), [findings and spark](docs/findings.md), [cleanup](docs/cleanup.md).

## Cleanup

Cleanup by hand always shows a preview first and waits for your confirmation. Named, tamed, equipped and modded things are left alone, and so is anything a player dropped. Removed things can't be brought back, so keep backups.

## Configuration

Settings are per world, in `world/serverconfig/servermedic-server.toml`. Run `/medic reload` after a change. All settings are explained in [docs/configuration.md](docs/configuration.md).

## Building

With a Java 17 JDK, run `./gradlew build`. The jar ends up in `build/libs`. More in [docs/development.md](docs/development.md).

## Help and license

See [SUPPORT.md](SUPPORT.md) for bugs and ideas, and [SECURITY.md](SECURITY.md) for security problems. Server Medic is released under the [MIT License](LICENSE).

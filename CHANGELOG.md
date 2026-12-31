# Changelog

## Unreleased

- `/medic` shows TPS, tick time, memory, CPU, garbage collection, and loaded chunks and entities
- `/medic history`, `/medic dimensions` and a live display above your hotbar
- Lag and high memory use are recorded as incidents and kept across restarts
- Chat alerts for admins, with a summary on join of what they missed
- `/medic report` saves a report you can share
- Per-world config that can be reloaded without a restart
- Works with LuckPerms and other mods that use Forge's permission system
- `/medic diagnose` counts what is in the loaded chunks and lists the fullest ones, without loading any
- `/medic inspect`, `/medic teleport`, `/medic entities` and `/medic chunks forced`
- `/medic findings` says what stands out compared with your server's normal state, and what to do next
- `/medic profiler` shows which spark commands help, if spark is installed
- `/medic clear` removes old items, experience orbs, arrows, common monsters and empty boats and minecarts, after a preview
- Named, tamed, equipped and modded things, and anything a player dropped, are never removed. `protected_zones` keeps whole areas out
- An audit log of every cleanup, and `/medic emergency stop`
- `/medic chunks unforce` and `/medic save`

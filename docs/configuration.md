# Configuration

The config lives at `<world>/serverconfig/servermedic-server.toml`. The first start creates it with comments and the allowed range for most values. [The default file](../src/main/resources/servermedic/default-config.toml) is the full list of settings.

Modpacks can ship their own version in `defaultconfigs/servermedic-server.toml`. It is copied into new worlds.

After a change, run `/medic reload`. Restarting works too.

## Reloading

A reload either applies the whole file or changes nothing. If the file is invalid or missing, the old settings stay in use and you see what is wrong. Changing anything under `[monitoring]` starts the history over.

## Settings

| Setting | Effect |
|---|---|
| `monitoring.sample_interval_seconds` | How often a sample is stored |
| `monitoring.history_minutes` | How far back samples go |
| `monitoring.dimension_statistics` | Turns the chunk and entity totals on or off |
| `monitoring.live_interval_seconds` | How often the live display updates |
| `alerts.enabled` | Turns chat alerts and join summaries on or off for everyone |
| `alerts.offline_summaries` | Turns only the join summaries on or off |
| `alerts.warning_tps`, `alerts.critical_tps` | Limits for incidents, and for the status and colors in `/medic` |
| `alerts.warning_mspt`, `alerts.critical_mspt` | The same for tick time. They also decide when Server Medic cuts back its optional work, then stops it |
| `alerts.warning_heap_percent` | Java memory use that counts as an incident |
| `alerts.sustained_duration_seconds` | How long trouble must last before it is an incident |
| `alerts.recovery_duration_seconds` | How long the server must be fine before the incident is over |
| `alerts.cooldown_seconds` | Shortest time between two alerts of the same kind |
| `incidents.enabled` | Whether incidents are recorded. Without them there are no alerts |
| `incidents.retention_days`, `incidents.maximum_records` | How long and how many incidents are kept |
| `diagnostics.enabled` | Whether scans can be started |
| `diagnostics.maximum_duration_seconds` | When a scan, preview or cleanup gives up |
| `diagnostics.allow_teleport` | Whether `/medic teleport` works |
| `diagnostics.top_results` | How many of the fullest chunks a scan lists |
| `diagnostics.maximum_candidates` | The most different entity and block entity types a scan keeps apart |
| `storage.maximum_reports` | How many reports are kept. The oldest is deleted first |
| `storage.maximum_report_kib` | The largest a report may be |
| `storage.audit_maximum_records`, `storage.audit_retention_days` | How much of the cleanup log is kept |
| `remediation.enabled` | Whether anything can be removed, released or saved by command |
| `remediation.confirmation_timeout_seconds` | How long the code of a preview works |
| `remediation.maximum_entities_per_tick`, `_per_operation`, `_per_hour` | How much cleanup may remove |
| `remediation.broadcast_cleanup` | Whether all players are told after a cleanup |
| `remediation.protection.*` | What cleanup leaves alone, see [cleanup.md](cleanup.md) |
| `resources.optional_tick_budget_ms` | Most time per tick for optional work |
| `resources.maximum_queue_entries` | How many jobs can wait |
| `resources.routine_target_mspt_overhead` | The target shown in `/medic overhead` |
| `resources.tracked_memory_target_mb` | Limit for the stored history |
| `permissions.view_level` | Who can see information |
| `permissions.alert_level` | Who gets alerts |
| `permissions.diagnose_level` | Who can scan and inspect |
| `permissions.teleport_level` | Who can teleport to chunks |
| `permissions.report_level` | Who can save reports |
| `permissions.remediate_level` | Who can clean up and use the emergency stop |
| `permissions.audit_level` | Who can see the cleanup history |
| `permissions.configure_level` | Who can reload the config, release chunks, save the world and lift the emergency stop |
| `permissions.luckperms_enabled` | Whether permission mods are asked |

## When something is wrong

One invalid value rejects the whole file. During a reload, the old settings stay. At a server start there are none, so the server still starts and the mod:

- logs each problem with the name of the setting
- uses the default values, with cleanup turned off
- limits every command to operator level 4
- leaves your file as it was

Missing settings use their defaults. A setting the mod doesn't recognise is logged and ignored, except under `[remediation]` and `[permissions]`. A typo there could leave you thinking a protection is on when it isn't, so it rejects the file.

## Settings with limits

- `require_confirmation`, `audit_logging`, `protect_tamed` and `protect_unknown_modded` can't be turned off.
- Villagers and traders are always kept, whatever `protect_villagers` says.
- `remediate_level` must be 3 or 4. `configure_level` and `override_protection_level` must be 4.
- `critical_tps` must be below `warning_tps`, and `critical_mspt` above `warning_mspt`.
- Entity limits must not decrease from tick to operation to hour.
- The history has to fit in `tracked_memory_target_mb`. The defaults use about 0.2 MB.
- Lists hold up to 256 entries, and there can be up to 16 policies.
- Automatic cleanup isn't in this version, so `enabled = true` for automation or a policy logs a warning and stays off.

## Why it isn't a normal Forge config

The file is in the usual Forge place and format, but the mod reads it directly. Forge would swap invalid values for defaults without rejecting the file, reload it on every save, and send its contents to every Forge client that joins.

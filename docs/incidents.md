# Incidents, alerts and reports

## What counts as an incident

| Kind | Starts when | Is over when |
|---|---|---|
| Lag | TPS is below `warning_tps` or the average tick is above `warning_mspt` | TPS is 0.5 above the warning limit and ticks are 10% below theirs |
| High memory | Java uses `warning_heap_percent` of its memory or more | It is more than 5 points below that |

The trouble has to last 30 seconds without a break, and the server has to be fine for 60 seconds before it is over. Both times are in the config. A short spike isn't an incident, and lag that comes and goes stays one incident.

Lag becomes critical once it has been past the critical limits for the same 30 seconds. It keeps its highest severity until it is over. High memory use is only ever a warning, because Java often fills its memory before cleaning up.

An incident tells you when the server struggled and how badly. It doesn't tell you why.

If the server stops during an incident, it is marked as cut short after the next start. Nothing is assumed about the time in between.

## Alerts

Everyone with `servermedic.alerts` gets a chat message when an incident starts, gets worse or ends. The server log gets the same alerts as `incident_opened`, `incident_escalated` and `incident_recovered`.

Alerts of one kind are at least `cooldown_seconds` apart. If more happens in that time, you get the latest news once the wait is over. One critical alert may skip the wait.

- `/medic alerts off` stops them for you.
- `/medic alerts severity critical` leaves out warnings.
- `/medic alerts ack <id>` silences one incident for you, unless it gets worse. `ack all` covers everything so far. Looking at an incident doesn't acknowledge it.

When you join, one message sums up what you haven't been told about yet. It also says if older incidents were already deleted.

## Reports

`/medic report` saves the current health, the last hour and up to 100 recent incidents. `/medic report incident <id>` saves one incident. You get a `.txt` file to read and a `.json` file for tools.

Reports have no player names or IDs, coordinates, addresses or file paths. They do include dimension names, which can hint at the mods you use. Nothing is sent anywhere.

## Files

Everything is in the `servermedic` folder inside the world.

| File | Content |
|---|---|
| `incidents.jsonl` | The incidents still kept |
| `preferences.json` | Alert settings and what each admin has seen, by player UUID |
| `reports/` | Saved reports |

The files of a cleanup are described in [cleanup.md](cleanup.md).

`incidents.jsonl` can hold older states of an incident too. The last line with its number counts. Deleted incidents leave the file at the next start at the latest.

Files are only written when something happens, never for routine measurements. An open incident is saved once a minute.

If a file is damaged, what can be read is kept and the damaged file is copied next to it as `.damaged-1` to `.damaged-3`. If the disk is full or the folder can't be written, monitoring goes on, saving is retried, and `/medic overhead` shows the reason. Files from a newer version of the mod are left alone, and so are links.

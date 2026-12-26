# Monitoring

Server Medic times every tick and stores a sample every 5 seconds. It keeps 60 minutes of samples in memory. They are gone after a restart, and nothing is written to disk.

## What the numbers mean

| Line | Meaning |
|---|---|
| TPS | Ticks finished per second of real time, at most 20 |
| Tick | How long the server worked on each tick. Above 50 ms it can't hold 20 TPS |
| p95, p99 | 95% or 99% of ticks were this fast or faster |
| Heap | Java memory in use, out of the most it may use, and the peak of the last minute. This isn't the machine's total memory. Hover to see what Java uses besides |
| CPU | The server process's share of all cores. 25% of 4 cores is one core fully busy |
| GC | How often Java cleaned up memory, and how long that took |
| Loaded | Chunks and entities in all dimensions, and how long ago they were counted |

"Warming up" means there is no complete sample yet. "Only 1m so far" means the server hasn't been running long enough to fill that window. "N/A" means the value can't be read on this system.

High heap use alone is normal. Java lets memory fill up before it cleans.

Status compares the last minute with the `warning` and `critical` limits under `[alerts]`. It tells you how the server is doing, not what is causing it.

## History

`/medic history` shows one window as a whole and then in six parts, oldest first, so you can see when things got slow. A part says "no data" if the server wasn't running then. The longest window needs `history_minutes` set to 60, which is the default.

## Live display

`/medic live` shows TPS, tick time and heap above your hotbar, averaged over the last 10 seconds. It only shows to you. It stops when you leave the server or lose permission, and you have to turn it on again yourself.

Minecraft fades that text after about 3 seconds, so a `live_interval_seconds` above 3 will blink.

## Accuracy

- TPS and tick time are separate measurements. Work between ticks, such as loading chunks, can lower TPS while tick time still looks fine.
- Percentiles are worked out from groups of similar tick times. They are never too low, and at most 9.1% too high. Averages and peaks are exact.
- Chunks include the partly loaded ones around the edge, so the number is higher than the view distance suggests.
- The entity count includes killed mobs in chunks that aren't ticking, because the game hasn't removed them yet.
- If nothing happens between two ticks for over a minute, that gap is treated as a pause and not as lag.

## Server Medic's own cost

`/medic overhead` shows the time the mod spends after each tick. That time is not part of the tick time in `/medic`. It leaves out the clock reading at the start of the tick and Forge's cost of calling the mod, which are too small to time from inside.

The mode shows how much optional work is allowed:

| Mode | When | Optional work |
|---|---|---|
| NORMAL | Ticks are fine | Full budget |
| THROTTLED | Recent ticks average `warning_mspt` or more | A quarter of the budget |
| DEGRADED | Something inside Server Medic failed in the last 5 minutes | A quarter of the budget |
| PAUSED | Recent ticks average `critical_mspt` or more | None. Chunk and entity totals stop updating too |

Tick timing always continues.

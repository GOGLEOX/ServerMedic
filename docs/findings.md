# Findings

`/medic findings` looks at what was already measured and says what stands out. It doesn't start a scan or change anything.

Findings are hints, not proof. Two things that happen at the same time don't have to belong together.

## How it decides

The last minute is compared with earlier samples from the same server run. At most 720 samples are used, which is an hour with the default settings. Samples from lag are left out, so trouble never starts to look normal. A value stands out if it is higher than usual by a clear amount, a clear share, and more than it normally moves up and down.

Two minutes after a start there is enough to compare. Before that, only the limits in the config count.

Each finding tells you:

| Line | Meaning |
|---|---|
| Measured | The numbers |
| Confidence | How sure it is that this is unusual. High means compared with normal samples, moderate means measured without a fair comparison, low means old or incomplete data |
| Meaning | What it may have to do with lag |
| Next | What to do |
| Note | What the numbers can't tell |

## What it looks for

| Name | Stands out when |
|---|---|
| `slow-ticks` | TPS or tick time is past the config limits, or ticks take twice as long as usual |
| `spikes` | A single tick took more than three times `critical_mspt` while the average is fine |
| `recurring-lag` | Three or more lag incidents started within a day. It says so if they come at regular times |
| `more-entities`, `more-chunks`, `more-players` | The server is slow and the total is clearly higher than usual |
| `crowded-chunk`, `machines` | The last scan found an active chunk with 150 or more entities or block entities |
| `items`, `experience`, `projectiles` | The last scan found 2,000 items, 1,000 orbs or 500 arrows and tridents |
| `memory` | The heap stayed above `warning_heap_percent` for a minute |
| `memory-cleanup` | Java spent a tenth of the time or more on cleaning up memory |
| `cpu` | The server used 90% or more of all cores |
| `last-incident` | What the counts were during the last lag, compared with before |
| `unexplained` | The server is slow and nothing else was found |

Scans older than ten minutes count less, and after an hour they are left out. While ticks are fine, crowds and full memory are only listed as worth knowing.

## spark

[spark](https://spark.lucko.me) is a separate mod that shows what the server spends its time on. Server Medic works without it.

`/medic profiler` shows whether spark is installed and suggests commands for it. Clicking one only puts it in your chat box. Server Medic never runs spark, and spark checks its own permissions.

spark uploads profiles to its website, where anyone with the link can see them. With `--save-to-file` a profile stays in the server's `config/spark` folder.

The commands were tried with spark 1.10.53. For any other version, `/medic profiler` only points to `/spark help`.

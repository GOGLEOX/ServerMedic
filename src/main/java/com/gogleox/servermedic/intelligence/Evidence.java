package com.gogleox.servermedic.intelligence;

import com.gogleox.servermedic.config.MedicConfig.Alerts;
import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.monitor.Reading;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;

/**
 * Everything the analysis looks at. The same evidence always leads to the same findings.
 *
 * @param now       {@link System#nanoTime()}, the same moment as {@code wall}
 * @param interval  how far apart samples are
 * @param readings  oldest first
 * @param incidents the newest ones, newest first
 * @param scan      the newest scan with a result, or null
 */
public record Evidence(
        long now,
        Instant wall,
        Duration interval,
        Alerts limits,
        List<Reading> readings,
        OptionalLong heapMax,
        List<Incident> incidents,
        Seen scan) {

    /**
     * What a scan saw.
     *
     * @param entities most common first
     * @param crowded  chunks with the most entities, fullest first
     * @param machines chunks with the most block entities, fullest first
     */
    public record Seen(Duration age, int percentRead, List<Tally.Count> entities, List<Spot> crowded,
                       List<Spot> machines) {

        public static Seen of(Scan scan, Instant wall) {
            return new Seen(Duration.between(scan.startedWall(), wall),
                    scan.total() == 0 ? 100 : (int) (scan.read() * 100L / scan.total()),
                    scan.sum().entities(), scan.entitySpots(), scan.blockSpots());
        }
    }
}

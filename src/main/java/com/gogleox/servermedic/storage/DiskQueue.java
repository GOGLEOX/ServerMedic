package com.gogleox.servermedic.storage;

import com.gogleox.servermedic.log.EventLog;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The one background thread that writes files. It only exists while there is something to write. */
public final class DiskQueue implements Executor {
    private static final int WAITING = 8;
    private static final Duration DRAIN = Duration.ofSeconds(5);

    private final ThreadPoolExecutor thread = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(WAITING), task -> {
                Thread worker = new Thread(task, "ServerMedic disk");
                worker.setDaemon(true);
                return worker;
            });

    public DiskQueue() {
        thread.allowCoreThreadTimeOut(true);
    }

    /** @throws RejectedExecutionException if too much is waiting already, or after {@link #close} */
    @Override
    public void execute(Runnable task) {
        thread.execute(task);
    }

    /** @return false if the disk didn't finish within a few seconds */
    public boolean close() {
        thread.shutdown();
        try {
            if (thread.awaitTermination(DRAIN.toSeconds(), TimeUnit.SECONDS)) {
                return true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        EventLog.warn("storage_timeout", "detail", "the disk was too slow, the last changes may be missing");
        return false;
    }
}

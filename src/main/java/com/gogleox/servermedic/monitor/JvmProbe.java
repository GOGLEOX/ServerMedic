package com.gogleox.servermedic.monitor;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Reads memory, processor and garbage collection figures from the JVM's standard beans. */
public final class JvmProbe implements Supplier<JvmReading> {
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final OperatingSystemMXBean system = ManagementFactory.getOperatingSystemMXBean();
    private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();

    @Override
    public JvmReading get() {
        MemoryUsage heap = memory.getHeapMemoryUsage();
        return new JvmReading(
                heap.getUsed(),
                heap.getCommitted(),
                known(heap.getMax()),
                memory.getNonHeapMemoryUsage().getUsed(),
                cpu(),
                total(collectors, GarbageCollectorMXBean::getCollectionCount),
                total(collectors, GarbageCollectorMXBean::getCollectionTime));
    }

    private OptionalDouble cpu() {
        double load = system instanceof com.sun.management.OperatingSystemMXBean process
                ? process.getProcessCpuLoad()
                : -1;
        return load >= 0 && load <= 1 ? OptionalDouble.of(load) : OptionalDouble.empty();
    }

    /** The beans use -1 for "not supported". One such answer makes the total unknown. */
    static <T> OptionalLong total(List<T> beans, ToLongFunction<T> value) {
        long total = 0;
        for (T bean : beans) {
            long part = value.applyAsLong(bean);
            if (part < 0) {
                return OptionalLong.empty();
            }
            total += part;
        }
        return beans.isEmpty() ? OptionalLong.empty() : OptionalLong.of(total);
    }

    private static OptionalLong known(long value) {
        return value > 0 ? OptionalLong.of(value) : OptionalLong.empty();
    }
}

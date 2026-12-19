package org.shadowrelay.core.stats;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** 线程安全的连接与流量计数器。 */
public final class RelayStats {
    private final AtomicInteger active = new AtomicInteger();
    private final LongAdder total = new LongAdder();
    private final LongAdder succeeded = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder bytesUp = new LongAdder();
    private final LongAdder bytesDown = new LongAdder();

    public void connectionOpened() {
        total.increment();
        active.incrementAndGet();
    }

    public void connectionClosed(boolean success) {
        active.decrementAndGet();
        if (success) {
            succeeded.increment();
        } else {
            failed.increment();
        }
    }

    public LongAdder upCounter() {
        return bytesUp;
    }

    public LongAdder downCounter() {
        return bytesDown;
    }

    public Snapshot snapshot() {
        return new Snapshot(active.get(), total.sum(), succeeded.sum(), failed.sum(),
                bytesUp.sum(), bytesDown.sum());
    }

    public record Snapshot(long active, long total, long succeeded, long failed,
                           long bytesUp, long bytesDown) {
    }
}

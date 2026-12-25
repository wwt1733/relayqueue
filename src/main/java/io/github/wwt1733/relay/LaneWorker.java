package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The direct SQL worker can also run in a separate headless JVM. */
@Component
@ConditionalOnProperty(name = "relay.demo-worker", havingValue = "true")
public class LaneWorker {

    private static final org.slf4j.Logger log = LoggerFactory.getLogger(LaneWorker.class);
    private final String worker = "node-" + UUID.randomUUID().toString().substring(0, 12);
    private final String lane;
    private final JobService service;
    private final Execution execution;
    private final MeterRegistry metrics;
    private final ThreadPoolExecutor pool;
    private final ScheduledExecutorService renew = Executors.newScheduledThreadPool(2);
    private final AtomicInteger inflight = new AtomicInteger();
    private volatile boolean stopped = false;

    public LaneWorker(
        JobService service,
        Execution execution,
        MeterRegistry metrics,
        @Value("${WORKER_LANE:demo}") String lane,
        @Value("${WORKER_THREADS:4}") int size
    ) {
        if (size < 1 || size > 32 || !lane.matches(NAME)) throw new IllegalArgumentException(
            "invalid worker settings"
        );
        this.lane = lane;
        this.service = service;
        this.execution = execution;
        this.metrics = metrics;
        this.pool = new ThreadPoolExecutor(size, size, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(size));
    }

    @Scheduled(fixedDelayString = "${WORKER_POLL_MS:500}")
    public void pull() {
        int room = pool.getCorePoolSize() - inflight.get();
        if (stopped || room <= 0) return;
        for (Dispatch d : service.claim(lane, new Pull(worker, room))) {
            inflight.incrementAndGet();
            try {
                pool.execute(() -> process(d));
            } catch (RejectedExecutionException shuttingDown) {
                inflight.decrementAndGet();
                // The reaper returns this reservation to the queue.
                metrics.counter("relay.worker.rejected").increment();
            }
        }
    }

    private void process(Dispatch d) {
        String id = d.job().id();
        var proof = new Proof(worker, d.leaseId());
        long renewMs = Math.max(250, Math.min(5000, (d.job().deadlineMs() - d.job().updatedMs()) / 3));
        ScheduledFuture<?> beat = null;
        try {
            beat = renew.scheduleAtFixedRate(
                () -> {
                    try {
                        service.heartbeat(id, proof);
                    } catch (RuntimeException e) {
                        metrics.counter("relay.worker.heartbeat.errors").increment();
                    }
                },
                renewMs,
                renewMs,
                TimeUnit.MILLISECONDS
            );
            var finished = service.settle(id, execution.run(d));
            metrics.counter("relay.worker.outcomes", "state", finished.state().name()).increment();
        } catch (Conflict late) {
            metrics.counter("relay.worker.fenced").increment();
        } catch (RuntimeException failed) {
            log.warn("Settlement unavailable for job {}. Lease recovery applies.", id, failed);
        } finally {
            if (beat != null) beat.cancel(false);
            inflight.decrementAndGet();
        }
    }

    @PreDestroy
    void stop() {
        stopped = true;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(12, TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        renew.shutdownNow();
    }
}

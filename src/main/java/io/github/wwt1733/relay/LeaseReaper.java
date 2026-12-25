package io.github.wwt1733.relay;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import io.micrometer.core.instrument.MeterRegistry;

@Component
@ConditionalOnProperty(name="relay.schedulers",matchIfMissing=true)
public class LeaseReaper {
    private final JobService service;
    private final MeterRegistry metrics;
    public LeaseReaper(JobService service,MeterRegistry metrics) {
        this.service=service;
        this.metrics=metrics;
    }
    @Scheduled(fixedDelayString="${relay.tick-ms}")
    public void reap() {
        int count=service.reclaim();
        if (count>0) metrics.counter("relay.leases.expired").increment(count);
    }
}

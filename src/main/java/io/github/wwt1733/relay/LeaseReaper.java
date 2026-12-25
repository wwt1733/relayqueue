package io.github.wwt1733.relay;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "relay.schedulers", matchIfMissing = true)
public class LeaseReaper {

    private final JobService service;
    private final MeterRegistry metrics;
    private final PlanService plans;

    public LeaseReaper(JobService service, MeterRegistry metrics, PlanService plans) {
        this.plans = plans;
        this.service = service;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${relay.tick-ms}")
    public void reap() {
        int count = service.reclaim();
        if (count > 0) metrics.counter("relay.leases.expired").increment(count);
    }

    @Scheduled(fixedDelayString = "${relay.tick-ms}")
    public void tick() {
        for (var ref : plans.due()) {
            try {
                metrics.counter("relay.schedule.shards").increment(plans.fire(ref));
            } catch (RuntimeException failure) {
                metrics.counter("relay.schedule.errors").increment();
                org.slf4j.LoggerFactory.getLogger(LeaseReaper.class).warn(
                    "Could not dispatch plan {} in {}",
                    ref.id(),
                    ref.lane(),
                    failure
                );
            }
        }
    }
}

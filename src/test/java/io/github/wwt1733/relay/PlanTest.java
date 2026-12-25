package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.PlanService.*;
import static io.github.wwt1733.relay.Task.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class PlanTest {

    @Autowired
    PlanService plans;

    @Autowired
    JobService jobs;

    @Autowired
    JobStore store;

    @Test
    void zonesAndDaylightSavingGap() {
        long before = Instant.parse("2026-03-08T05:00:00Z").toEpochMilli();
        assertThat(Instant.ofEpochMilli(next("0 30 2 * * *", "America/New_York", before))).isEqualTo(
            Instant.parse("2026-03-09T06:30:00Z")
        );
        assertThat(Instant.ofEpochMilli(next("0 30 14 * * *", "Asia/Shanghai", before))).isEqualTo(
            Instant.parse("2026-03-08T06:30:00Z")
        );
        assertThatThrownBy(() -> next("* * * * * *", "bad/zone", before)).isInstanceOf(
            IllegalArgumentException.class
        );
    }

    @Test
    void simultaneousTicksCreateExactlyFourShardsOnce() throws Exception {
        String lane = "L-" + UUID.randomUUID();
        jobs.settings(lane, new Settings(5, true, 30000, 0));
        var def = new Definition(
            "0 15 10 * * *",
            "Asia/Shanghai",
            4,
            new Work("aggregate", Map.of("day", "today"), 1, 3, 300),
            true,
            0
        );
        plans.save(lane, "daily", def);
        store.sql().update("update cron_plan set next_ms=100 where lane_id=?", lane);
        var ref = new Ref(lane, "daily");
        assertThat(plans.fire(ref)).isZero();
        jobs.settings(lane, new Settings(5, false, 30000, 1));
        assertThat(plans.due()).contains(ref);
        var pool = Executors.newFixedThreadPool(6);
        try {
            int issued = 0;
            var calls = Collections.<Callable<Integer>>nCopies(18, () -> plans.fire(ref));
            for (var result : pool.invokeAll(calls)) issued += result.get();
            assertThat(issued).isEqualTo(4);
        } finally {
            pool.shutdownNow();
        }
        assertThat(store.recent(lane, null, 10))
            .extracting(j -> j.work().payload().get("_shard"))
            .containsExactlyInAnyOrder("0", "1", "2", "3");
        assertThat(plans.list(lane).get(0).lastMs()).isEqualTo(100);
        assertThat(plans.due()).doesNotContain(ref);
    }
}

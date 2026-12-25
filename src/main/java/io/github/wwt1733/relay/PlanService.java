package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Coalesce outages into one scheduled occurrence. A tick and all its shards commit together. */
@Service
public class PlanService {

    public record Definition(
        @NotBlank @Size(max = 100) String cron,
        @NotBlank @Size(max = 64) String zone,
        @Min(1) @Max(32) int shards,
        @NotNull @Valid Work work,
        boolean enabled,
        @Min(0) long expectedRevision
    ) {}

    public record Plan(
        String lane,
        String id,
        String cron,
        String zone,
        int shards,
        Work work,
        boolean enabled,
        long nextMs,
        Long lastMs,
        long revision
    ) {}

    public record Ref(String lane, String id) {}

    private final JobStore store;
    private final JobService jobs;
    private final ObjectMapper mapper;

    public PlanService(JobStore store, JobService jobs, ObjectMapper mapper) {
        this.store = store;
        this.jobs = jobs;
        this.mapper = mapper;
    }

    static long next(String cron, String zone, long after) {
        try {
            var local = Instant.ofEpochMilli(after).atZone(ZoneId.of(zone));
            var due = CronExpression.parse(cron).next(local);
            if (due == null) throw new IllegalArgumentException("unreachable cron expression");
            return due.toInstant().toEpochMilli();
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException("unknown time zone");
        }
    }

    private RowMapper<Plan> row() {
        return (r, n) ->
            new Plan(
                r.getString("lane_id"),
                r.getString("plan_id"),
                r.getString("cron_spec"),
                r.getString("zone_name"),
                r.getInt("shards"),
                mapper.readValue(r.getString("work_spec"), Work.class),
                r.getBoolean("enabled"),
                r.getLong("next_ms"),
                r.getObject("last_ms", Long.class),
                r.getLong("revision")
            );
    }

    public List<Plan> list(String lane) {
        return store.sql().query("select * from cron_plan where lane_id=? order by plan_id", row(), lane);
    }

    private Plan lock(String lane, String id) {
        return store.one(
            store
                .sql()
                .query("select * from cron_plan where lane_id=? and plan_id=? for update", row(), lane, id)
        );
    }

    @Transactional
    public Plan save(String lane, String id, Definition plan) {
        store.lane(lane, true);
        long next = next(plan.cron(), plan.zone(), store.now());
        String work = mapper.writeValueAsString(plan.work());
        if (
            plan.work().payload().size() > 30 ||
            plan.work().payload().containsKey("_shard") ||
            plan.work().payload().containsKey("_shards")
        ) throw new IllegalArgumentException("shard metadata");
        if (plan.expectedRevision() == 0) {
            store.sql().update(
                """
                insert into cron_plan(lane_id,plan_id,cron_spec,zone_name,shards,work_spec,enabled,next_ms,revision)
                values(?,?,?,?,?,?,?,?,1)
                """,
                lane,
                id,
                plan.cron(),
                plan.zone(),
                plan.shards(),
                work,
                plan.enabled(),
                next
            );
        } else if (
            store.sql().update(
                """
                update cron_plan set cron_spec=?,zone_name=?,shards=?,work_spec=?,enabled=?,next_ms=?,revision=revision+1
                where lane_id=? and plan_id=? and revision=?
                """,
                plan.cron(),
                plan.zone(),
                plan.shards(),
                work,
                plan.enabled(),
                next,
                lane,
                id,
                plan.expectedRevision()
            ) != 1
        ) throw new Conflict("plan_version_changed");
        return lock(lane, id);
    }

    public List<Ref> due() {
        return store.sql().query(
            """
            select p.lane_id,p.plan_id from cron_plan p join lane l on p.lane_id=l.lane_id
            where p.enabled=true and l.paused=false and p.next_ms<=? order by p.next_ms,p.plan_id limit 32
            """,
            (r, n) -> new Ref(r.getString(1), r.getString(2)),
            store.now()
        );
    }

    @Transactional
    public int fire(Ref ref) {
        if (store.lane(ref.lane(), true).paused()) return 0;
        Plan plan = lock(ref.lane(), ref.id());
        long now = store.now();
        if (!plan.enabled() || plan.nextMs() > now) return 0;
        long next = next(plan.cron(), plan.zone(), now);
        for (int i = 0; i < plan.shards(); i++) {
            var w = plan.work();
            var data = new TreeMap<>(w.payload());
            data.put("_shard", String.valueOf(i));
            data.put("_shards", String.valueOf(plan.shards()));
            var task = new Work(w.handler(), data, w.priority(), w.maxAttempts(), w.backoffMs());
            String key = "~cron:" + plan.id() + ":" + plan.nextMs() + ":" + i;
            jobs.enqueue(ref.lane(), new Submit(key, task, 0), null, "scheduler");
        }
        store
            .sql()
            .update(
                "update cron_plan set last_ms=next_ms,next_ms=? where lane_id=? and plan_id=?",
                next,
                ref.lane(),
                ref.id()
            );
        return plan.shards();
    }
}

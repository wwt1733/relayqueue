package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JobService {

    private final JobStore store;

    public JobService(JobStore store) {
        this.store = store;
    }

    @Transactional
    public Lane settings(String name, Settings s) {
        if (s.expectedRevision() == 0) {
            store
                .sql()
                .update(
                    "insert into lane(lane_id,capacity,paused,lease_ms) values(?,?,?,?)",
                    name,
                    s.capacity(),
                    s.paused(),
                    s.leaseMs()
                );
        } else if (
            store.sql().update(
                """
                update lane set capacity=?,paused=?,lease_ms=?,revision=revision+1
                where lane_id=? and revision=?
                """,
                s.capacity(),
                s.paused(),
                s.leaseMs(),
                name,
                s.expectedRevision()
            ) != 1
        ) {
            throw new Conflict("lane_version_changed");
        }
        return store.lane(name, false);
    }

    @Transactional
    public Job submit(String lane, Submit body) {
        store.lane(lane, true);
        return enqueue(lane, body, null, "client");
    }

    // Called only with the lane locked. One idempotency namespace per lane.
    Job enqueue(String lane, Submit body, String original, String actor) {
        var existing = store
            .sql()
            .query("select * from task where lane_id=? and request_key=?", store.mapper(), lane, body.key());
        if (!existing.isEmpty()) {
            Job prev = existing.get(0);
            if (
                !prev.work().equals(body.work()) ||
                prev.delayMs() != body.delayMs() ||
                !Objects.equals(prev.replayOf(), original)
            ) throw new Conflict("key_reused");
            return prev;
        }
        String id = UUID.randomUUID().toString();
        Work work = body.work();
        long now = store.now();
        store.sql().update(
            """
            insert into task(job_id,lane_id,request_key,handler,payload,priority,max_attempts,
              backoff_ms,delay_ms,created_ms,due_ms,state,updated_ms,replay_of)
            values(?,?,?,?,?,?,?,?,?,?,?,'QUEUED',?,?)
            """,
            id,
            lane,
            body.key(),
            work.handler(),
            store.encode(work.payload()),
            work.priority(),
            work.maxAttempts(),
            work.backoffMs(),
            body.delayMs(),
            now,
            now + body.delayMs(),
            now,
            original
        );
        store.record(
            id,
            now,
            original == null ? "ENQUEUED" : "REPLAY",
            0,
            actor,
            original == null ? "" : original
        );
        return store.job(id, false);
    }

    @Transactional
    public List<Dispatch> claim(String lane, Pull pull) {
        var config = store.lane(lane, true);
        long now = store.now();
        // Registration shares the lane lock, so simultaneous first pulls cannot duplicate a row.
        if (
            store.sql().update(
                """
                update worker_activity set last_seen_ms=? where lane_id=? and worker_id=?
                """,
                now,
                lane,
                pull.worker()
            ) == 0
        ) store.sql().update("insert into worker_activity values(?,?,?,0)", lane, pull.worker(), now);
        if (config.paused()) return List.of();
        int busy = store
            .sql()
            .queryForObject(
                "select count(*) from task where lane_id=? and state='RUNNING'",
                Integer.class,
                lane
            );
        int available = Math.min(pull.count(), config.capacity() - busy);
        if (available <= 0) return List.of();
        var picked = store.sql().query(
            """
            select * from task where lane_id=? and state in ('QUEUED','RETRY') and due_ms<=?
            order by priority desc, due_ms, created_ms, job_id limit ? for update skip locked
            """,
            store.mapper(),
            lane,
            now,
            available
        );
        var leases = new ArrayList<Dispatch>();
        for (var job : picked) {
            String token = UUID.randomUUID().toString();
            store.sql().update(
                """
                update task set state='RUNNING',attempts=attempts+1,owner_id=?,lease_id=?,
                deadline_ms=?,updated_ms=?,revision=revision+1 where job_id=?
                """,
                pull.worker(),
                token,
                now + config.leaseMs(),
                now,
                job.id()
            );
            store.record(job.id(), now, "CLAIMED", job.attempts() + 1, pull.worker(), "");
            leases.add(new Dispatch(store.job(job.id(), false), token));
        }
        if (!leases.isEmpty()) store
            .sql()
            .update(
                "update worker_activity set claimed=claimed+? where lane_id=? and worker_id=?",
                leases.size(),
                lane,
                pull.worker()
            );
        return leases;
    }

    private long verify(Job job, Proof proof) {
        long now = store.now();
        if (
            job.state() != State.RUNNING ||
            !proof.worker().equals(job.owner()) ||
            job.deadlineMs() <= now ||
            store
                .sql()
                .queryForObject(
                    "select count(*) from task where job_id=? and lease_id=?",
                    Integer.class,
                    job.id(),
                    proof.leaseId()
                ) != 1
        ) throw new Conflict("stale_lease");
        return now;
    }

    @Transactional
    public long heartbeat(String id, Proof proof) {
        var job = store.job(id, true);
        long now = verify(job, proof);
        long deadline = now + store.lane(job.lane(), false).leaseMs();
        store.sql().update("update task set deadline_ms=?,updated_ms=? where job_id=?", deadline, now, id);
        store
            .sql()
            .update(
                "update worker_activity set last_seen_ms=? where lane_id=? and worker_id=?",
                now,
                job.lane(),
                proof.worker()
            );
        return deadline;
    }

    @Transactional
    public Job settle(String id, Result r) {
        var job = store.job(id, true);
        long now = verify(job, r.proof());
        return finish(job, now, r.success(), r.permanent(), r.detail(), job.owner());
    }

    private Job finish(Job job, long now, boolean success, boolean permanent, String detail, String actor) {
        var state = success
            ? State.DONE
            : permanent || job.attempts() >= job.work().maxAttempts()
              ? State.DEAD
              : State.RETRY;
        long due = state == State.RETRY ? now + Backoff.retryMs(job.work().backoffMs(), job.attempts()) : now;
        store.sql().update(
            """
            update task set state=?,outcome=?,due_ms=?,owner_id=null,lease_id=null,deadline_ms=null,
               updated_ms=?,revision=revision+1 where job_id=?
            """,
            state.name(),
            detail,
            due,
            now,
            job.id()
        );
        store.record(job.id(), now, state.name(), job.attempts(), actor, detail);
        return store.job(job.id(), false);
    }

    @Transactional
    public int reclaim() {
        long now = store.now();
        var expired = store.sql().query(
            """
            select * from task where state='RUNNING' and deadline_ms<=? order by deadline_ms,job_id
            limit 100 for update skip locked
            """,
            store.mapper(),
            now
        );
        for (Job job : expired) finish(job, now, false, false, "lease expired", "reaper");
        return expired.size();
    }

    @Transactional
    public Job cancel(String id, Revision revision) {
        var job = store.job(id, true);
        if (job.state() == State.CANCELLED) return job;
        if (
            job.revision() != revision.expectedRevision() ||
            job.state() == State.DONE ||
            job.state() == State.DEAD
        ) throw new Conflict("job_not_cancellable");
        long now = store.now();
        store.sql().update(
            """
            update task set state='CANCELLED',lease_id=null,owner_id=null,deadline_ms=null,
            updated_ms=?,revision=revision+1 where job_id=?
            """,
            now,
            id
        );
        store.record(id, now, "CANCELLED", job.attempts(), "operator", "");
        return store.job(id, false);
    }

    @Transactional
    public Job replay(String id) {
        var job = store.job(id, false);
        store.lane(job.lane(), true);
        job = store.job(id, true);
        if (job.state() != State.DEAD) throw new Conflict("not_dead");
        return enqueue(job.lane(), new Submit("~replay:" + id, job.work(), 0), id, "operator");
    }
}

package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;
import static org.assertj.core.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class JobServiceTest {

    @Autowired
    JobService service;

    @Autowired
    JobStore store;

    String lane;

    @BeforeEach
    void setUp() {
        lane = "L-" + UUID.randomUUID();
        service.settings(lane, new Settings(5, false, 60000, 0));
    }

    Submit request(String key, int priority) {
        return new Submit(key, new Work("send", Map.of("message", key), priority, 3, 200), 0);
    }

    Job create(String key) {
        return service.submit(lane, request(key, 1));
    }

    Dispatch claim(String worker) {
        return service.claim(lane, new Pull(worker, 1)).get(0);
    }

    Proof proof(Dispatch d) {
        return new Proof(d.job().owner(), d.leaseId());
    }

    Result ok(Dispatch d) {
        return new Result(proof(d), true, false, "ok");
    }

    <T> List<T> race(int count, IntFunction<T> action) throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        try {
            var jobs = new ArrayList<Callable<T>>();
            for (int i = 0; i < count; i++) {
                int n = i;
                jobs.add(() -> action.apply(n));
            }
            var out = new ArrayList<T>();
            for (var f : pool.invokeAll(jobs, 60, TimeUnit.SECONDS)) out.add(f.get());
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void idempotentWithinLane() throws Exception {
        var submissions = race(32, i -> create("ticket"));
        assertThat(submissions.stream().map(Job::id).distinct().toList()).hasSize(1);
        assertThatThrownBy(() -> service.submit(lane, request("ticket", 7))).isInstanceOf(Conflict.class);
        assertThat(store.log(submissions.get(0).id())).hasSize(1);
    }

    @Test
    void concurrentClaimDoesNotOversubscribe() throws Exception {
        for (int i = 0; i < 30; i++) create("task-" + i);
        var picks = race(16, i -> service.claim(lane, new Pull("W" + i, 2)));
        var jobs = picks.stream().flatMap(List::stream).toList();
        assertThat(jobs).hasSize(5);
        assertThat(
            jobs
                .stream()
                .map(d -> d.job().id())
                .distinct()
        ).hasSize(5);
        for (var d : jobs) service.settle(d.job().id(), ok(d));
        assertThat(service.claim(lane, new Pull("refill", 40))).hasSize(5);
    }

    @Test
    void expiredOwnerCannotCommitEvenUnderTheSameWorkerName() {
        var id = create("new").id();
        var d = claim("alpha");
        assertThat(service.heartbeat(id, proof(d))).isGreaterThanOrEqualTo(d.job().deadlineMs());
        store.sql().update("update task set deadline_ms=0 where job_id=?", id);
        assertThatThrownBy(() -> service.settle(id, ok(d))).isInstanceOf(Conflict.class);
        assertThat(service.reclaim()).isGreaterThanOrEqualTo(1);
        store.sql().update("update task set due_ms=1 where job_id=?", id);
        var replacement = claim("alpha");
        assertThat(replacement.leaseId()).isNotEqualTo(d.leaseId());
        assertThatThrownBy(() -> service.heartbeat(id, proof(d))).isInstanceOf(Conflict.class);
        assertThatThrownBy(() -> service.settle(id, ok(d))).isInstanceOf(Conflict.class);
        assertThat(service.settle(id, ok(replacement)).state()).isEqualTo(State.DONE);
        assertThat(store.log(id))
            .extracting(History::action)
            .containsExactly("ENQUEUED", "CLAIMED", "RETRY", "CLAIMED", "DONE");
    }

    @Test
    void finiteBackoffAndOneReplayChild() throws Exception {
        String id = create("bad").id();
        for (int i = 1; i <= 3; i++) {
            var d = claim("worker");
            var result = service.settle(id, new Result(proof(d), false, false, "upstream timeout"));
            assertThat(result.state()).isEqualTo(i == 3 ? State.DEAD : State.RETRY);
            if (i < 3) {
                assertThat(result.dueMs() - result.updatedMs()).isBetween(100L << (i - 1), 200L << (i - 1));
                store.sql().update("update task set due_ms=0 where job_id=?", id);
            }
        }
        var copies = race(20, i -> service.replay(id));
        assertThat(copies.stream().map(Job::id).distinct()).hasSize(1);
        assertThat(copies.get(0).replayOf()).isEqualTo(id);
        assertThat(store.job(id, false).state()).isEqualTo(State.DEAD);
        assertThat(store.log(id)).hasSize(7);
    }

    @Test
    void cancelledAndPermanentFailuresStayTerminal() {
        String id = create("cancel").id();
        var d = claim("alpha");
        assertThatThrownBy(() -> service.cancel(id, new Revision(1))).isInstanceOf(Conflict.class);
        service.cancel(id, new Revision(d.job().revision()));
        assertThatThrownBy(() -> service.settle(id, ok(d))).isInstanceOf(Conflict.class);
        var invalid = create("invalid");
        var task = claim("beta");
        assertThat(
            service.settle(invalid.id(), new Result(proof(task), false, true, "schema error")).state()
        ).isEqualTo(State.DEAD);
        assertThat(service.claim(lane, new Pull("other", 1))).isEmpty();
    }

    @Test
    void pauseDelayPriorityAndGroupIsolation() {
        String other = "L-" + UUID.randomUUID();
        service.settings(other, new Settings(2, false, 5000, 0));
        service.submit(other, request("same", 1));
        create("same");
        service.submit(lane, request("urgent", 9));
        service.submit(lane, new Submit("later", request("later", 9).work(), 3600000));
        service.settings(lane, new Settings(5, true, 60000, 1));
        assertThat(service.claim(lane, new Pull("A", 1))).isEmpty();
        assertThat(service.claim(other, new Pull("A", 2))).hasSize(1);
        assertThatThrownBy(() -> service.settings(lane, new Settings(5, false, 60000, 1))).isInstanceOf(
            Conflict.class
        );
        service.settings(lane, new Settings(5, false, 60000, 2));
        assertThat(service.claim(lane, new Pull("B", 10)))
            .extracting(x -> x.job().key())
            .containsExactly("urgent", "same");
    }

    @Test
    void onlyOneCompletionCanWin() throws Exception {
        var id = create("race").id();
        var task = claim("race");
        var responses = race(24, i -> {
            try {
                service.settle(id, ok(task));
                return true;
            } catch (Conflict expected) {
                return false;
            }
        });
        assertThat(responses.stream().filter(Boolean::booleanValue)).hasSize(1);
        assertThat(store.log(id)).hasSize(3);
    }

    @Test
    void jitterDoesNotOverflow() {
        for (int i = 0; i < 100; i++) assertThat(Backoff.retryMs(3600000, 30)).isBetween(1800000L, 3600000L);
    }
}

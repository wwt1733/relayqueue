package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;
import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class ExecutionTest {

    @Autowired
    JobService service;

    @Autowired
    JobStore store;

    @Autowired
    Execution execution;

    private Dispatch submit(Map<String, String> payload) {
        String id = UUID.randomUUID().toString();
        var job = service.submit("demo", new Submit(id, new Work("delivery.record", payload, 8, 3, 200), 0));
        var dispatch = service.claim("demo", new Pull("blue", 1)).get(0);
        assertThat(dispatch.job().id()).isEqualTo(job.id());
        return dispatch;
    }

    @Test
    void lostAckAfterBusinessCommitDoesNotDuplicateWrite() {
        String order = UUID.randomUUID().toString();
        var d = submit(Map.of("order", order, "content", "arrived", "fault", "after-write"));
        var retry = service.settle(d.job().id(), execution.run(d));
        assertThat(retry.state()).isEqualTo(State.RETRY);
        store.sql().update("update task set due_ms=0 where job_id=?", retry.id());
        var next = service.claim("demo", new Pull("green", 1)).get(0);
        var done = service.settle(retry.id(), execution.run(next));
        assertThat(done.state()).isEqualTo(State.DONE);
        assertThat(done.outcome()).isEqualTo("reused existing receipt");
        assertThat(
            store
                .sql()
                .queryForObject(
                    "select count(*) from delivery_receipt where business_id=?",
                    Integer.class,
                    order
                )
        ).isOne();
        var conflict = submit(Map.of("order", order, "content", "different"));
        assertThat(service.settle(conflict.job().id(), execution.run(conflict)).state()).isEqualTo(
            State.DEAD
        );
    }
}

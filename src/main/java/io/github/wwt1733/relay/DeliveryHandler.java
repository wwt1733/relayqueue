package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import java.util.concurrent.TimeoutException;
import org.springframework.dao.DuplicateKeyException;

/** Simulates the boundary with a downstream delivery ledger, committed before scheduler ack. */
@RelayHandler(name = "delivery.record")
public class DeliveryHandler implements Execution.Handler {

    private final JobStore store;

    public DeliveryHandler(JobStore store) {
        this.store = store;
    }

    @Override
    public String run(Job job) throws Exception {
        var params = job.work().payload();
        String id = params.getOrDefault("order", "");
        String content = params.getOrDefault("content", "");
        if (
            !id.matches(REQUEST) || content.isBlank() || content.length() > 300
        ) throw new Execution.InvalidWork("invalid receipt");
        boolean created;
        try {
            store.sql().update(
                """
                insert into delivery_receipt(lane_id,business_id,content_stamp,first_job,written_ms)
                values(?,?,?,?,?)
                """,
                job.lane(),
                id,
                content,
                job.id(),
                store.now()
            );
            created = true;
        } catch (DuplicateKeyException seen) {
            var old = store.sql().queryForObject(
                """
                select content_stamp from delivery_receipt where lane_id=? and business_id=?
                """,
                String.class,
                job.lane(),
                id
            );
            if (!content.equals(old)) throw new Execution.InvalidWork("business key conflict");
            created = false;
        }
        if (
            "demo".equals(job.lane()) && created && "after-write".equals(params.get("fault"))
        ) throw new TimeoutException("synthetic lost response after commit");
        return created ? "recorded" : "reused existing receipt";
    }
}

package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

/** A periodic rollup. Shards partition receipt ids by the first byte of their originating UUID. */
@RelayHandler(name = "delivery.summary")
public class LaneSummaryHandler implements Execution.Handler {

    private final JobStore store;

    public LaneSummaryHandler(JobStore store) {
        this.store = store;
    }

    @Override
    public String run(Job job) {
        int index, total;
        try {
            index = Integer.parseInt(job.work().payload().getOrDefault("_shard", "0"));
            total = Integer.parseInt(job.work().payload().getOrDefault("_shards", "1"));
        } catch (NumberFormatException e) {
            throw new Execution.InvalidWork("invalid partition");
        }
        if (total < 1 || total > 32 || index < 0 || index >= total) throw new Execution.InvalidWork(
            "invalid partition"
        );
        String start = String.format("%02x", (256 * index) / total);
        String end = index == total - 1 ? "g" : String.format("%02x", (256 * (index + 1)) / total);
        int count = store.sql().queryForObject(
            """
            select count(*) from delivery_receipt where lane_id=? and first_job>=? and first_job<?
            """,
            Integer.class,
            job.lane(),
            start,
            end
        );
        return "shard " + (index + 1) + "/" + total + " receipts=" + count;
    }
}

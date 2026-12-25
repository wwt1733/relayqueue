CREATE TABLE worker_activity (
    lane_id VARCHAR(64) NOT NULL REFERENCES lane(lane_id),
    worker_id VARCHAR(80) NOT NULL,
    last_seen_ms BIGINT NOT NULL,
    claimed BIGINT NOT NULL,
    PRIMARY KEY(lane_id,worker_id)
);
CREATE INDEX worker_online ON worker_activity(last_seen_ms);

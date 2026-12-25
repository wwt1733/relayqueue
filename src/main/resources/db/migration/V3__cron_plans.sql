CREATE TABLE cron_plan (
    lane_id VARCHAR(64) NOT NULL REFERENCES lane(lane_id),
    plan_id VARCHAR(64) NOT NULL,
    cron_spec VARCHAR(100) NOT NULL,
    zone_name VARCHAR(64) NOT NULL,
    shards INT NOT NULL CHECK(shards BETWEEN 1 AND 32),
    work_spec TEXT NOT NULL,
    enabled BOOLEAN NOT NULL,
    next_ms BIGINT NOT NULL,
    last_ms BIGINT,
    revision BIGINT NOT NULL,
    PRIMARY KEY(lane_id,plan_id)
);
CREATE INDEX due_plans ON cron_plan(enabled,next_ms);

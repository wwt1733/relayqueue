CREATE TABLE delivery_receipt (
    lane_id VARCHAR(64) NOT NULL,
    business_id VARCHAR(120) NOT NULL,
    content_stamp VARCHAR(300) NOT NULL,
    first_job VARCHAR(36) NOT NULL REFERENCES task(job_id),
    written_ms BIGINT NOT NULL,
    PRIMARY KEY(lane_id,business_id)
);

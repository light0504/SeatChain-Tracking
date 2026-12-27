CREATE TABLE tracking_trip_metrics (
    trip_id BIGINT PRIMARY KEY,
    route_id BIGINT NOT NULL,
    route_name VARCHAR(150),
    vehicle VARCHAR(40),
    first_recorded_at BIGINT NOT NULL,
    last_recorded_at BIGINT NOT NULL,
    distance_meters DOUBLE PRECISION NOT NULL DEFAULT 0,
    sample_count BIGINT NOT NULL DEFAULT 0,
    gap_detected BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at BIGINT NOT NULL
);

CREATE INDEX tracking_metrics_date ON tracking_trip_metrics(first_recorded_at, trip_id);
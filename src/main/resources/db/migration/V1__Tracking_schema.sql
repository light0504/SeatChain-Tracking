CREATE TABLE tracking_routes (route_id BIGINT PRIMARY KEY, body TEXT NOT NULL);

CREATE TABLE tracking_snapshots (
    session_id VARCHAR(64) PRIMARY KEY,
    trip_id BIGINT NOT NULL,
    body TEXT NOT NULL,
    updated_at BIGINT NOT NULL
);

CREATE INDEX tracking_trip_updated ON tracking_snapshots(trip_id, updated_at);

CREATE INDEX tracking_updated ON tracking_snapshots(updated_at);

CREATE TABLE tracking_points (
    session_id VARCHAR(64) NOT NULL,
    point_id VARCHAR(64) NOT NULL,
    recorded_at BIGINT NOT NULL,
    body TEXT NOT NULL,
    PRIMARY KEY(session_id, point_id)
);

CREATE INDEX tracking_point_recorded ON tracking_points(recorded_at);

CREATE TABLE tracking_guards (guard_id INTEGER PRIMARY KEY);

INSERT INTO
    tracking_guards(guard_id)
VALUES
    (0),
(1),
(2),
(3),
(4),
(5),
(6),
(7),
(8),
(9),
(10),
(11),
(12),
(13),
(14),
(15),
(16),
(17),
(18),
(19),
(20),
(21),
(22),
(23),
(24),
(25),
(26),
(27),
(28),
(29),
(30),
(31);
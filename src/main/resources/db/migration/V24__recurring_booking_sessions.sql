CREATE TABLE booking_sessions (
    booking_id UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    scheduled_start TIMESTAMPTZ NOT NULL,
    scheduled_end TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (booking_id, scheduled_start),
    CHECK (scheduled_start < scheduled_end)
);

ALTER TABLE proposals ADD COLUMN weekly_occurrences INTEGER NOT NULL DEFAULT 1
    CHECK (weekly_occurrences BETWEEN 1 AND 12);

INSERT INTO service_categories (id, parent_id, name_en, name_am, description, active, created_at, updated_at)
VALUES ('10000000-0000-4000-8000-000000000009', NULL, 'Tutoring', 'የግል ትምህርት',
        'Individual or recurring tutoring sessions.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT DO NOTHING;

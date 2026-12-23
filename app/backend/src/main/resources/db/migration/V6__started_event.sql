-- How often each named subscriber has begun handling an event (T27), so one cut off part-way is
-- repeated once and not for ever. RabbitMQ's own count will not do: it also counts events sent to a
-- connection that had died, which nobody began.
CREATE TABLE started_event (
    subscriber TEXT    NOT NULL,
    message_id TEXT    NOT NULL,
    starts     INTEGER NOT NULL,
    -- When it was first begun, in milliseconds since the epoch, so old rows can be deleted.
    started_at INTEGER NOT NULL,
    PRIMARY KEY (subscriber, message_id)
);

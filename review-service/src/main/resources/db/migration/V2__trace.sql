-- The trace that the message belongs to, as a W3C traceparent.
ALTER TABLE outbox ADD COLUMN trace varchar(60);

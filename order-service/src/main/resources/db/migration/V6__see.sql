-- The trace that the message belongs to, as a W3C traceparent.
ALTER TABLE outbox ADD COLUMN trace varchar(60);

-- For the list of stuck orders.
ALTER TABLE orders
    ADD COLUMN step_since    timestamptz NOT NULL DEFAULT now(),  -- when the saga last got further
    ADD COLUMN cooking_since timestamptz;                         -- when the kitchen said that it knows
ALTER TABLE orders ALTER COLUMN step_since DROP DEFAULT;
UPDATE orders SET cooking_since = now() WHERE status = 'CONFIRMED';  -- not asked at the time

CREATE INDEX orders_open ON orders (step_since) WHERE status NOT IN ('DELIVERED', 'CANCELLED');

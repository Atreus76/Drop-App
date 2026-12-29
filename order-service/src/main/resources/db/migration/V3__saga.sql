-- Where the saga of each order stands. After a crash, order-service continues from here.
ALTER TABLE orders
    ADD COLUMN payment_state   varchar(20) NOT NULL DEFAULT 'NONE',
    ADD COLUMN payment_attempt integer     NOT NULL DEFAULT 0,
    ADD COLUMN payment_message text,
    ADD COLUMN cancel_reason   varchar(30),
    ADD COLUMN undoing         varchar(20),   -- the undo step whose reply we wait for
    ADD COLUMN deadline        timestamptz;   -- null when nothing can time out
ALTER TABLE orders ALTER COLUMN payment_state DROP DEFAULT, ALTER COLUMN payment_attempt DROP DEFAULT;

-- Orders from before the saga existed get the normal time to pay.
UPDATE orders SET deadline = now() + interval '15 minutes' WHERE status = 'PENDING_PAYMENT';

CREATE INDEX orders_deadline ON orders (deadline) WHERE deadline IS NOT NULL;

-- Messages waiting to be sent to Kafka. A sent message is deleted.
CREATE TABLE outbox (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,  -- the sending order
    message_id uuid         NOT NULL UNIQUE,
    topic      varchar(100) NOT NULL,
    order_id   uuid         NOT NULL,
    payload    text         NOT NULL,
    created_at timestamptz  NOT NULL DEFAULT now()
);

-- IDs of messages whose work is done.
CREATE TABLE inbox (
    message_id  uuid PRIMARY KEY,
    received_at timestamptz NOT NULL DEFAULT now()
);

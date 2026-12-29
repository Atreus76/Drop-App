CREATE TABLE payment (
    order_id         uuid PRIMARY KEY,
    status           varchar(20)  NOT NULL,
    attempt          integer      NOT NULL,
    amount           bigint       NOT NULL,  -- whole đồng
    payment_method   varchar(200),           -- the provider's ID for the card, never a card number
    provider_id      varchar(200),
    cancel_requested boolean      NOT NULL,  -- release the hold as soon as we know whether there is one
    tries            integer      NOT NULL,
    next_try_at      timestamptz             -- null when there is nothing to ask the provider
);
CREATE INDEX payment_due ON payment (next_try_at) WHERE next_try_at IS NOT NULL;

-- What the simulated card provider has done. It stands in for Stripe's own records.
CREATE TABLE simulated_card_operation (
    idempotency_key varchar(100) PRIMARY KEY,
    order_id        uuid        NOT NULL,
    kind            varchar(10) NOT NULL,  -- HOLD, CHARGE, RELEASE or DECLINE
    amount          bigint      NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX simulated_card_operation_order ON simulated_card_operation (order_id);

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

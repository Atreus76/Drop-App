-- An order as the kitchen sees it. The status of the whole order lives in order-service.
CREATE TABLE ticket (
    order_id      uuid PRIMARY KEY,
    restaurant_id uuid REFERENCES restaurant (id),  -- null when a cancel came before the request
    order_number  bigint      NOT NULL,
    status        varchar(20) NOT NULL,
    answer_by     timestamptz,
    received_at   timestamptz NOT NULL,
    changed_at    timestamptz NOT NULL
);
CREATE INDEX ticket_restaurant ON ticket (restaurant_id, received_at DESC);

CREATE TABLE ticket_item (
    order_id uuid         NOT NULL REFERENCES ticket (order_id),
    position integer      NOT NULL,
    name     varchar(120) NOT NULL,
    quantity integer      NOT NULL,
    PRIMARY KEY (order_id, position)
);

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

-- One mail to one customer. The text is written when the news comes in, and sent when the mail server takes it.
CREATE TABLE notification (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,  -- the sending order
    order_id    uuid         NOT NULL,
    customer_id uuid         NOT NULL,
    kind        varchar(20)  NOT NULL,
    subject     varchar(300) NOT NULL,
    body        text         NOT NULL,
    status      varchar(10)  NOT NULL DEFAULT 'WAITING',  -- WAITING, SENT or FAILED
    tries       integer      NOT NULL DEFAULT 0,
    next_try    timestamptz  NOT NULL DEFAULT now(),
    created_at  timestamptz  NOT NULL DEFAULT now(),
    sent_at     timestamptz,
    problem     varchar(500)  -- why the last try failed
);
CREATE INDEX notification_order ON notification (order_id, id);
CREATE INDEX notification_waiting ON notification (next_try) WHERE status = 'WAITING';

-- IDs of messages whose work is done.
CREATE TABLE inbox (
    message_id  uuid PRIMARY KEY,
    received_at timestamptz NOT NULL DEFAULT now()
);

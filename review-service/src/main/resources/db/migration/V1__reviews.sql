-- One row per delivered order. It becomes a review when the customer writes one.
CREATE TABLE review (
    order_id      uuid PRIMARY KEY,
    customer_id   uuid        NOT NULL,
    restaurant_id uuid        NOT NULL,
    delivered_at  timestamptz NOT NULL,
    stars         smallint CHECK (stars BETWEEN 1 AND 5),
    text          varchar(1000),
    author        varchar(255),
    written_at    timestamptz
);
CREATE INDEX review_restaurant ON review (restaurant_id, written_at DESC) WHERE stars IS NOT NULL;

-- The sum, so that a new review changes two numbers instead of counting all the others again.
CREATE TABLE rating (
    restaurant_id uuid PRIMARY KEY,
    stars         bigint NOT NULL,
    count         bigint NOT NULL,
    version       bigint NOT NULL
);

-- Messages waiting to be sent to Kafka. A sent message is deleted.
CREATE TABLE outbox (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,  -- the sending order
    message_id  uuid         NOT NULL UNIQUE,
    topic       varchar(100) NOT NULL,
    message_key uuid         NOT NULL,
    payload     text         NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now()
);

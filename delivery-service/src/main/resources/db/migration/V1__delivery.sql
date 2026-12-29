CREATE TABLE driver (
    id       uuid PRIMARY KEY,       -- the user ID in Keycloak
    name     varchar(120) NOT NULL,
    status   varchar(20)  NOT NULL,  -- OFFLINE, AVAILABLE, OFFERED or BUSY
    order_id uuid UNIQUE,            -- the offer or job; one order never has two drivers
    lat      double precision NOT NULL,
    lng      double precision NOT NULL,
    seen_at  timestamptz  NOT NULL,
    CHECK ((order_id IS NOT NULL) = (status IN ('OFFERED', 'BUSY')))
);
CREATE INDEX driver_available ON driver (seen_at) WHERE status = 'AVAILABLE';

CREATE TABLE delivery (
    order_id         uuid PRIMARY KEY,
    status           varchar(20)  NOT NULL,
    order_number     bigint       NOT NULL,
    restaurant_name  varchar(120) NOT NULL,
    pickup_lat       double precision NOT NULL,
    pickup_lng       double precision NOT NULL,
    dropoff_lat      double precision NOT NULL,
    dropoff_lng      double precision NOT NULL,
    delivery_address varchar(300) NOT NULL,
    driver_note      varchar(300),
    driver_id        uuid,
    food_ready       boolean      NOT NULL,
    due_at           timestamptz  -- when to search again, or when the offer ends; null when nothing is due
);
CREATE INDEX delivery_due ON delivery (due_at) WHERE due_at IS NOT NULL;

-- Who was asked for which order, so that nobody is asked twice.
CREATE TABLE offer (
    order_id   uuid        NOT NULL REFERENCES delivery (order_id),
    driver_id  uuid        NOT NULL REFERENCES driver (id),
    offered_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (order_id, driver_id)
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

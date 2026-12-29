CREATE TABLE orders (
    id               uuid PRIMARY KEY,
    number           bigint GENERATED ALWAYS AS IDENTITY (START WITH 1001) UNIQUE,  -- the short number people read out
    customer_id      uuid         NOT NULL,  -- the user ID in Keycloak
    status           varchar(30)  NOT NULL,
    restaurant_id    uuid         NOT NULL,
    restaurant_name  varchar(120) NOT NULL,  -- copied when the order is placed
    food_total       bigint       NOT NULL CHECK (food_total > 0),  -- whole đồng
    delivery_fee     bigint       NOT NULL CHECK (delivery_fee >= 0),
    delivery_address varchar(300) NOT NULL,
    driver_note      varchar(300),
    placed_at        timestamptz  NOT NULL,
    version          integer      NOT NULL
);
CREATE INDEX orders_customer ON orders (customer_id, placed_at DESC);

-- Names and prices are copies, so that later menu changes never alter an old order.
CREATE TABLE order_line (
    order_id     uuid         NOT NULL REFERENCES orders (id),
    position     integer      NOT NULL,
    menu_item_id uuid         NOT NULL,
    name         varchar(120) NOT NULL,
    unit_price   bigint       NOT NULL CHECK (unit_price > 0),
    quantity     integer      NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, position)
);

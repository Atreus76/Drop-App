CREATE TABLE restaurant (
    id          uuid PRIMARY KEY,
    owner_id    uuid         NOT NULL,  -- the user ID in Keycloak
    name        varchar(120) NOT NULL,
    description varchar(500) NOT NULL DEFAULT ''
);
CREATE INDEX restaurant_owner ON restaurant (owner_id);

CREATE TABLE menu_item (
    id            uuid PRIMARY KEY,
    restaurant_id uuid         NOT NULL REFERENCES restaurant (id),
    name          varchar(120) NOT NULL,
    description   varchar(500) NOT NULL,
    price         bigint       NOT NULL CHECK (price > 0),  -- whole đồng
    available     boolean      NOT NULL,
    created_at    timestamptz  NOT NULL
);
CREATE INDEX menu_item_restaurant ON menu_item (restaurant_id, created_at);

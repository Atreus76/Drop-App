-- Finds pieces of words quickly, and words that are almost the same.
CREATE EXTENSION pg_trgm;

-- A copy of what restaurant-service announces. It can always be built again from there.
CREATE TABLE restaurant (
    id           uuid PRIMARY KEY,
    menu_version bigint       NOT NULL,
    name         varchar(120) NOT NULL,
    description  varchar(500) NOT NULL
);

-- What people search in: one row per dish on sale, and one per restaurant (dish_id is null).
CREATE TABLE entry (
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    dish_id       uuid,
    name          varchar(120),
    price         bigint,
    own_words     text NOT NULL,  -- see Words: ' pho bo tai '
    all_words     text NOT NULL   -- with the words of the restaurant, so that 'hanh pho' finds the dish
);
CREATE INDEX entry_restaurant ON entry (restaurant_id);
CREATE INDEX entry_words ON entry USING gin (all_words gin_trgm_ops);

-- Apart from the restaurant, because either may arrive first.
CREATE TABLE rating (
    restaurant_id uuid PRIMARY KEY,
    version       bigint        NOT NULL,
    average       numeric(3, 2) NOT NULL,
    count         bigint        NOT NULL
);

ALTER TABLE orders
    ADD COLUMN pickup_lat   double precision NOT NULL DEFAULT 21.0285,  -- orders from before: the city centre
    ADD COLUMN pickup_lng   double precision NOT NULL DEFAULT 105.8542,
    ADD COLUMN driver_id    uuid,
    ADD COLUMN driver_name  varchar(120),
    ADD COLUMN picked_up_at timestamptz,
    ADD COLUMN delivered_at timestamptz;
ALTER TABLE orders ALTER COLUMN pickup_lat DROP DEFAULT, ALTER COLUMN pickup_lng DROP DEFAULT;

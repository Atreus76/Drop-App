ALTER TABLE orders ADD COLUMN dropoff_lat double precision, ADD COLUMN dropoff_lng double precision;
UPDATE orders SET dropoff_lat = pickup_lat, dropoff_lng = pickup_lng;  -- unknown for orders from before
ALTER TABLE orders ALTER COLUMN dropoff_lat SET NOT NULL, ALTER COLUMN dropoff_lng SET NOT NULL;

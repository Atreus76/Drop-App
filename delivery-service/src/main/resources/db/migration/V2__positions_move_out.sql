-- tracking-service keeps the positions now.
DROP INDEX driver_available;
ALTER TABLE driver DROP COLUMN lat, DROP COLUMN lng, DROP COLUMN seen_at;

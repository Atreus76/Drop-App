-- A customer who sends the same order again, because the first answer got lost, must not get two.
ALTER TABLE orders ADD COLUMN idempotency_key uuid;
ALTER TABLE orders ADD UNIQUE (customer_id, idempotency_key);

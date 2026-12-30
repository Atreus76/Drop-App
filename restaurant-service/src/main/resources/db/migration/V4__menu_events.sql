ALTER TABLE restaurant ADD COLUMN menu_version bigint NOT NULL DEFAULT 1;

-- Not every message is about an order any more.
ALTER TABLE outbox RENAME COLUMN order_id TO message_key;

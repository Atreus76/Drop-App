-- The trace that the mail belongs to, as a W3C traceparent.
ALTER TABLE notification ADD COLUMN trace varchar(60);

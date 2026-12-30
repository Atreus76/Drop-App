#!/bin/sh
# One database and one login per service. Runs once, when the data volume is empty.
set -eu

create() {
  psql -v ON_ERROR_STOP=1 -U postgres -v name="$1" -v password="$2" <<'SQL'
CREATE ROLE :"name" LOGIN PASSWORD :'password';
CREATE DATABASE :"name" OWNER :"name";
REVOKE CONNECT ON DATABASE :"name" FROM PUBLIC;
SQL
}

create restaurant "$RESTAURANT_DB_PASSWORD"
create orders "$ORDER_DB_PASSWORD"
create payment "$PAYMENT_DB_PASSWORD"
create delivery "$DELIVERY_DB_PASSWORD"
create notification "$NOTIFICATION_DB_PASSWORD"
create search "$SEARCH_DB_PASSWORD"
create review "$REVIEW_DB_PASSWORD"

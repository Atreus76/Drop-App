# Load test

Whole orders, at a rate that goes up in steps: browse, order, pay, accept, find a driver, charge, cook, deliver.

```sh
export COMPOSE_FILE=docker-compose.yml:docker-compose.observe.yml
docker compose down -v
DRIVERS=500 SPEED_KMH=20000 OFFER_TIME=5s TRACES=0.05 docker compose up -d --build --wait
RATES=1,8 STEP=40 docker compose run --rm load-test      # warms up Java; ignore these numbers
RATES=8,16,24,32 STEP=60 docker compose run --rm load-test
```

`RATES` are new orders per second, `STEP` is seconds per rate. The drivers are this fast so that the test measures the software, not the
traffic in Hà Nội. At the end it prints what each part did at each rate.

## Result, 2026-12-30

**The first part to slow down is the outbox of order-service.** It sends one message, waits until Kafka has it, deletes it, and only then
takes the next one. One order needs eight messages from order-service, more than from any other service. So its queue fills up first, while
every other queue stays short, no message waits to be read, and order-service itself uses about an eighth of the machine.

Everything ran on one computer with 4 cores: all services, PostgreSQL, Redis, Kafka, 500 drivers and the test itself.

| New orders per second | 8 | 16 | 24 | 32 |
|---|---|---|---|---|
| Messages waiting in the outbox of order-service, most | 8 | 139 | 115 | 180 |
| They wait, 95% less than | 0.2 s | 0.55 s | 1.0 s | 1.0 s |
| The same in the next slowest service | 0.15 s | 0.2 s | 0.3 s | 0.25 s |
| Payment to "money held", typical | 1.1 s | 1.5 s | 2.4 s | 2.8 s |
| Restaurant's yes to "confirmed", typical | 4.1 s | 5.8 s | 9.3 s | 15.6 s |
| One request, typical | 20 ms | 150 ms | 600 ms | 1.0 s |

No request failed and every order was confirmed. Eight orders per second are easy: that is almost 29,000 in an hour.

**How we know that it is the cause.** We changed only that part, so that it sends the first message of up to 100 orders at once, and ran it
again. At 32 orders per second the wait fell from 1.0 to 0.24 seconds, "money held" from 2.8 to 1.8, and "confirmed" from 15.6 to 11.5.

**What comes next.** Requests still got slow (0.7 s). Every request goes through the one gateway, 330 per second from the drivers alone, and by then
the machine has no free core. More of the same on one computer does not help; a second computer would.

That change is not in the code. The simple version is easier to follow and is enough for this project. To relieve it: take only the oldest message of each
order (`SELECT DISTINCT ON (order_id)`), send those at the same time, wait for all, and delete the ones Kafka took. The messages of one order stay in sequence.

## It also found two mistakes

- **Two services were killed** at 32 orders per second. Java was allowed to use 60% of a container's memory for objects, and threads and network
  buffers needed more than the rest. Now it is 40%, and nothing restarts.
- **Free drivers got no offers** once more than 500 busy ones waited near a restaurant. delivery-service asks who the nearest drivers are, and
  tracking-service does not know who is busy. Now it asks again for more when all of the nearest 100 are busy.

## What it does not show

- Right after a start, Java is slow. With 500 drivers and new orders at once, requests failed for about a minute.
- One restaurant gets all the orders, with one customer account. Real orders would spread out.
- The card provider is simulated and answers at once.

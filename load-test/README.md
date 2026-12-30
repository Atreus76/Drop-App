# Load test

Whole orders, at a rate that goes up in steps: browse, order, pay, accept, find a driver, charge, cook, deliver.

```sh
export COMPOSE_FILE=docker-compose.yml:docker-compose.observe.yml
docker compose down -v
DRIVERS=500 SPEED_KMH=20000 OFFER_TIME=5s TRACES=0.05 docker compose up -d --build --wait
RATES=2,8,16,24,32 docker compose run --rm load-test   # warms up Java: ignore these numbers
RATES=8,16,24,32 docker compose run --rm load-test
```

`RATES` are new orders per second, `STEP` is seconds per rate. The drivers are this fast so that the test measures the software, not the
traffic in Hà Nội. At the end it prints what each part did at each rate.

## Result, 2026-12-30

**The first part to slow down is the outbox of order-service, from about 24 new orders per second.** It sends one message, waits until Kafka
has it, deletes it, and only then takes the next one. One order needs eight messages from order-service, more than from any other service. So its
queue fills up first, while every other queue stays short, no message waits to be read, and order-service itself uses about an eighth of the machine.

Everything ran on one computer with 4 cores: all services, PostgreSQL, Redis, Kafka, 500 drivers and the test itself.

| New orders per second | 8 | 16 | 24 | 32 |
|---|---|---|---|---|
| Messages waiting in the outbox of order-service, most | 18 | 16 | 93 | 235 |
| They wait, 95% less than | 0.13 s | 0.22 s | 0.75 s | 0.74 s |
| The same in the next slowest service | 0.11 s | 0.14 s | 0.24 s | 0.23 s |
| Payment to "money held", typical | 1.0 s | 1.0 s | 1.8 s | 2.7 s |
| Restaurant's yes to "confirmed", typical | 4.0 s | 4.1 s | 7.8 s | 12.5 s |
| One request, typical | 6 ms | 12 ms | 320 ms | 740 ms |

No request failed and every order was confirmed. k6 could not start 401 of the 4,800 orders in time, most likely at the highest rates, so the last column is a
little lower than it says. Sixteen orders per second are easy: that is 57,600 in an hour.

**How we know that it is the cause.** We changed only that part, so that it sends the oldest message of up to 100 orders at once, and ran it
again on the same warm system:

| At 32 orders per second | One at a time | 100 orders at once |
|---|---|---|
| Messages waiting, most | 235 | 23 |
| They wait, 95% less than | 0.74 s | 0.24 s |
| "Money held", typical | 2.7 s | 1.6 s |
| "Confirmed", typical | 12.5 s | 10.3 s |

The tester measured the same effect on the outbox (0.64 s to 0.22 s), but on their run customers hardly noticed: 5.8 s to 5.3 s until "confirmed".

**What comes next.** With the changed outbox, requests still got slow (0.5 s). By then the machine has no free core, and every request goes through
the one gateway, 330 per second from the drivers alone. A second computer would help, more of the same on this one would not.

That change is not in the code. The simple version is easier to follow and is enough for this project. To relieve it: take only the oldest message of each
order (`SELECT DISTINCT ON (order_id)`), send those at the same time, wait for all, and delete the ones Kafka took. The messages of one order stay in sequence.

**Far too much.** At 90 per second nothing restarted, and every order that came in was confirmed. k6 could start only two thirds of them.

## It also found two mistakes

- **Services were killed for using too much memory.** Java got 60% of a 512 MB container for objects, but classes, compiled code and threads need about
  300 MB more. Now it is a third of 640 MB, and the most we saw in use was 510 MB.
- **Free drivers got no offers** once more than 500 busy ones waited near a restaurant. delivery-service asks who the nearest drivers are, and
  tracking-service does not know who is busy. Now it asks again for more when all of the nearest 100 are busy.

## What it does not show

- Right after a start, Java is slow. With 500 drivers and many new orders at once, requests can fail for about a minute.
- One restaurant gets all the orders, with one customer account. Real orders would spread out.
- The card provider is simulated and answers at once.
- When a run is broken off, or orders take more than two minutes, drivers keep waiting for food that nobody cooks. Start the next run with `down -v`.

# Drop

A food delivery platform built as microservices: a customer orders, the restaurant accepts, a driver is found,
the card is charged, and the customer watches the driver arrive. Java 21, Spring Boot, PostgreSQL, Redis, Kafka, Keycloak.

**Now:** phases 0 to 5. A customer orders and the money is held; the restaurant accepts; a driver is found; the card is charged and
cooking starts; the driver brings the food while the customer watches on a map. If anything fails before the charge, the steps that ran are
undone. Customers get a mail at each step, search for dishes, and review what was delivered. Traces, metrics and a load test are next.

## Run it

You need JDK 21, and Docker with about 6 GB of memory.

```sh
./mvnw -DskipTests package && docker compose up -d --build --wait
```

Then open <http://localhost:8080>. The first start downloads about 2 GB of images.

| Demo user | Role | Notes |
|---|---|---|
| `customer1`, `customer2` | customer | |
| `owner1` | restaurant | owns Bếp Cô Hạnh |
| `owner2` | restaurant | owns Bánh Mì Sơn |
| `driver1` | driver | see below |
| `admin1` | admin | API only |

Every demo password is `password`. The Keycloak console is at <http://localhost:8180> (`admin` / `admin`).
These are for your own computer only: Compose binds every port to `127.0.0.1`. Do not deploy with them.

Pay with the test card `4242 4242 4242 4242`, or see a decline with `4000 0000 0000 0002`. Log in as `owner1` in a second
browser window to accept the order. One of 100 simulated drivers then takes it. They drive about 10 times faster than real ones.

The mails to customers are at <http://localhost:8025>. They never leave your computer.

To deliver it yourself, start with `DRIVERS=0 docker compose up -d --wait` and log in as `driver1` in a third window.

If you ran an earlier phase, delete its data once with `docker compose down -v`: each phase adds a database and
changes the Keycloak realm.

To stop: `docker compose down`. Add `-v` to also delete all data.

## Folders

| Folder | What it is |
|---|---|
| `gateway` | The single entry point. Checks tokens, forwards `/api/**`, serves the web pages |
| `restaurant-service` | Restaurants, menus and kitchen tickets |
| `order-service` | Orders, and the saga that leads each one through its steps |
| `payment-service` | Holds, charges and releases money, through a simulated card provider or Stripe |
| `delivery-service` | Offers each order to the nearest drivers, one after the other |
| `tracking-service` | Knows where drivers are, and shows it to customers live. Runs twice |
| `notification-service` | Mails customers at each step of their order |
| `search-service` | Finds restaurants and dishes |
| `review-service` | Ratings and reviews of delivered orders |
| `driver-simulator` | 100 fake drivers that use the same API as a real one |
| `messages` | The messages the services send each other: the only shared code |
| `web` | The web pages, in plain JavaScript |
| `infra` | Database setup and the Keycloak realm |
| `e2e-tests` | Tests that use the running system from outside |
| `docs` | [The API](docs/api.md), [the messages](docs/messages.md) and [decisions](docs/decisions) |

## Test it

```sh
./mvnw verify                   # each service alone; needs Docker for a real PostgreSQL and Kafka
cd e2e-tests && ../mvnw test    # everything together; start the system first
```

The first command also runs on GitHub on every push.

## Settings

Environment variables for `docker compose up`, or lines in a `.env` file:

| Name | Normal value | Meaning |
|---|---|---|
| `PAYMENT_DEADLINE` | `15m` | How long an order waits to be paid |
| `RESTAURANT_DEADLINE` | `5m` | How long the restaurant has to answer |
| `DRIVER_DEADLINE` | `10m` | How long the search for a driver may take |
| `OFFER_TIME` | `30s` | How long one driver has to answer |
| `DRIVER_SILENCE` | `30s` | A driver who is silent for longer gets no offers |
| `DRIVERS` | `100` | Number of simulated drivers |
| `TICK_MS`, `SPEED_KMH` | `3000`, `300` | How often they report, and how fast they drive |
| `PAYMENT_RETRY_DELAY` | `1s` | First wait before asking the card provider again. It doubles each time |
| `MAIL_HOST`, `MAIL_PORT` | `mailpit`, `1025` | The mail server |
| `MAIL_RETRY_DELAY`, `MAIL_GIVE_UP_AFTER` | `1s`, `24h` | First wait before sending a mail again, and when to stop trying |
| `STRIPE_SECRET_KEY` | empty | A Stripe **test** key, `sk_test_...`. Empty means simulated cards. Live keys are refused |

The Stripe code is tested only against a stand-in for Stripe, not yet with a real test key.

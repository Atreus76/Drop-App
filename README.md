# Drop

A food delivery platform built as microservices: a customer orders, the restaurant accepts, a driver is found,
the card is charged, and the customer watches the driver arrive. Java 21, Spring Boot, PostgreSQL, Kafka, Keycloak.

**Now:** phases 0 and 1. A customer can log in, read a menu and place an order. Payment and the order saga are next.

## Run it

You need JDK 21 and Docker.

```sh
./mvnw -DskipTests package && docker compose up -d --build --wait
```

Then open <http://localhost:8080>. The first start downloads about 2 GB of images.

| Demo user | Role | Notes |
|---|---|---|
| `customer1`, `customer2` | customer | |
| `owner1` | restaurant | owns Bếp Cô Hạnh |
| `owner2` | restaurant | owns Bánh Mì Sơn |
| `driver1`, `admin1` | driver, admin | nothing to do yet |

Every demo password is `password`. The Keycloak console is at <http://localhost:8180> (`admin` / `admin`).
These are for your own computer only: Compose binds every port to `127.0.0.1`. Do not deploy with them.

To stop: `docker compose down`. Add `-v` to also delete all data.

## Folders

| Folder | What it is |
|---|---|
| `gateway` | The single entry point. Checks tokens, forwards `/api/**`, serves the web pages |
| `restaurant-service` | Restaurants and menus |
| `order-service` | Orders, and the one view of where each stands |
| `web` | The web pages, in plain JavaScript |
| `infra` | Database setup and the Keycloak realm |
| `e2e-tests` | Tests that use the running system from outside |
| `docs` | [The API](docs/api.md) and [decisions](docs/decisions) |

## Test it

```sh
./mvnw verify                   # each service alone; needs Docker for a real PostgreSQL
cd e2e-tests && ../mvnw test    # everything together; start the system first
```

The first command also runs on GitHub on every push.

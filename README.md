# Drop

A food delivery platform built as microservices: a customer orders, the restaurant accepts, a driver is found,
the card is charged, and the customer watches the driver arrive. Java 21, Spring Boot, PostgreSQL, Redis, Kafka, Keycloak.

**Now:** phases 0 to 7, the whole plan. A customer orders and the money is held; the restaurant accepts; a driver is found; the card is charged and
cooking starts; the driver brings the food while the customer watches on a map. If anything fails before the charge, the steps that ran are
undone. Customers get a mail at each step, search for dishes, and review what was delivered. An admin sees orders that
are stuck, and why. Traces, metrics and a load test show what the system does. It runs with
Docker Compose, or on a local Kubernetes cluster where one service can be updated while orders keep coming.

## Run it

You need JDK 21, and Docker with about 7 GB of memory.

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
| `admin1` | admin | sees orders that are stuck |

Every demo password is `password`. The Keycloak console is at <http://localhost:8180> (`admin` / `admin`).
These are for your own computer only: Compose binds every port to `127.0.0.1`. Do not deploy with them.

Pay with the test card `4242 4242 4242 4242`, or see a decline with `4000 0000 0000 0002`. Log in as `owner1` in a second
browser window to accept the order. One of 100 simulated drivers then takes it. They drive about 10 times faster than real ones.

The mails to customers are at <http://localhost:8025>. They never leave your computer.

To deliver it yourself, start with `DRIVERS=0 docker compose up -d --wait` and log in as `driver1` in a third window.

If you ran an earlier phase, delete its data once with `docker compose down -v`: each phase adds a database and
changes the Keycloak realm.

To stop: `docker compose down`. Add `-v` to also delete all data.

## See inside

```sh
export COMPOSE_FILE=docker-compose.yml:docker-compose.observe.yml   # on Windows: ; instead of :
docker compose up -d --wait
```

This adds about 1 GB of memory. The system runs the same without it.

- <http://localhost:3000>: a dashboard. Red at the top means that someone should look.
- <http://localhost:16686>: traces. To follow one order through all services, choose the service `order-service` and search for the tag
  `order.id=` with the ID from the address of the order page. Each press of a button is one trace.
- [load-test](load-test/README.md): how many orders it can take, and what gets slow first.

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
| `infra` | Database setup, the Keycloak realm and the dashboard |
| `k8s` | The same system on a local Kubernetes cluster |
| `load-test` | Whole orders at a growing rate, and what they showed |
| `e2e-tests` | Tests that use the running system from outside |
| `docs` | [The API](docs/api.md), [the messages](docs/messages.md) and [decisions](docs/decisions) |

## Run it on Kubernetes

You also need [kind](https://kind.sigs.k8s.io/docs/user/quick-start/#installation) and [kubectl](https://kubernetes.io/docs/tasks/tools/),
and about 8 GB of memory for Docker. On Windows, use WSL. Stop Docker Compose first, because both use the same addresses.

```sh
docker compose down
k8s/deploy.sh
```

This creates a cluster named `drop` inside Docker, builds everything and waits until it is ready. All addresses and demo users above stay the same, but the
data is separate.

**Update one service.** Change its code and run `k8s/deploy.sh` again. Only that service is replaced, one copy at a time, and nobody notices.
To watch: `kubectl config use-context kind-drop`, `kubectl config set-context --current --namespace drop`, then `kubectl get pods -w`.

| To | Run |
|---|---|
| Take an update back | `kubectl rollout undo deployment/order-service`. Also undo it in the code, or the next `deploy.sh` brings it back |
| Read the log of a service | `kubectl logs deployment/order-service --all-pods --tail 50` |
| See what a copy does when killed | `kubectl delete pod --force <name>` |
| Look into the database | `kubectl exec -it postgres-0 -- psql -U postgres orders` |
| Use Stripe's test mode | `kubectl create secret generic stripe --from-literal=key=sk_test_...`, then `kubectl rollout restart deployment/payment-service` |
| Pause, and go on | `docker stop drop-control-plane`, `docker start drop-control-plane` |
| Delete everything | `kind delete cluster --name drop` |

Why it is built this way: [decision 11](docs/decisions/011-kubernetes.md).

## Test it

```sh
./mvnw verify                   # each service alone; needs Docker for a real PostgreSQL and Kafka
cd e2e-tests && ../mvnw test    # everything together; start the system first
```

The first command also runs on GitHub on every push.

## Settings

Environment variables for `docker compose up` (on Kubernetes: `env` in `k8s/services.yaml`), or lines in a `.env` file:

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
| `STUCK_AFTER` | `2m` | An order that waits longer than this for a service is listed as stuck |
| `STUCK_AFTER_WORK` | `60m` | The same while people work: cooking and driving |
| `TRACES` | `1` | Which part of the requests is traced. `0.1` is one in ten |
| `STRIPE_SECRET_KEY` | empty | A Stripe **test** key, `sk_test_...`. Empty means simulated cards. Live keys are refused |

The Stripe code is tested only against a stand-in for Stripe, not yet with a real test key.

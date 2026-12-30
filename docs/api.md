# API

Everything goes through the gateway, `http://localhost:8080`. Send the token as `Authorization: Bearer <token>`.
Amounts are whole đồng. IDs are UUIDs. Times are ISO 8601 in UTC.

| Call | Who | Success |
|---|---|---|
| `GET /api/me` | logged in | 200 `{id, username, name, roles}` |
| `GET /api/delivery-fee` | anyone | 200 `{deliveryFee}` |
| `GET /api/restaurants` | anyone | 200 `[{id, name, description, location: {lat, lng}}]` |
| `GET /api/restaurants/mine` | RESTAURANT | 200, same shape, only their own |
| `GET /api/restaurants/{id}/menu` | anyone | 200 `{restaurant: {id, name, description, location}, items: [item]}` |
| `POST /api/restaurants/{id}/menu/items` | its owner | 201 item |
| `PATCH /api/restaurants/{id}/menu/items/{itemId}` | its owner | 200 item |
| `DELETE /api/restaurants/{id}/menu/items/{itemId}` | its owner | 204 |
| `POST /api/orders` | CUSTOMER | 201 order, with a `Location` header |
| `GET /api/orders` | CUSTOMER | 200, their 50 newest: `[{id, number, status, restaurantName, total, placedAt, pickedUpAt}]` |
| `GET /api/orders/{id}` | CUSTOMER | 200 order, only their own |
| `POST /api/orders/{id}/payment` | CUSTOMER | 202 order. Body `{paymentMethod}`. The result comes later: read the order |
| `POST /api/orders/{id}/cancel` | CUSTOMER | 200 order. Repeating it is fine |
| `GET /api/restaurants/{id}/tickets` | its owner | 200 `[ticket]`: NEW, ACCEPTED, COOKING and READY, oldest first |
| `POST /api/restaurants/{id}/tickets/{orderId}/accept`, `/reject`, `/ready` | its owner | 204. Repeating it is fine |
| `GET /api/payments/{orderId}` | ADMIN | 200 payment |
| `GET /api/drivers` | ADMIN | 200 `[{id, name, status, orderId}]` |
| `GET /api/admin/orders/stuck` | ADMIN | 200 `[stuck order]`, the longest wait first, at most 100. See [Stuck orders](#stuck-orders) |
| `POST /api/admin/orders/{id}/resend` | ADMIN | 202. Sends the message of the current step again. Repeating it is fine |
| `PUT /api/driver/online` | DRIVER | 200 driver view. Body `{name}` |
| `GET /api/driver` | DRIVER | 200 driver view. Ask every 3 seconds to hear about jobs |
| `PUT /api/tracking/position` | DRIVER | 204. Body `{lat, lng}`. Send it every 3 seconds |
| WebSocket `/api/tracking/orders/{orderId}/live` | the order's customer | see [Follow a driver](#follow-a-driver) |
| `GET /api/search?q=` | anyone | 200 `[hit]`, see [Search](#search) |
| `GET /api/ratings` | anyone | 200 `[{restaurantId, average, count}]`, only restaurants with reviews |
| `GET /api/reviews?restaurantId=` | anyone | 200 `{average, count, reviews: [{stars, text, author, writtenAt}]}`, the 50 newest |
| `GET /api/reviews/orders/{orderId}` | the order's CUSTOMER | 200 own review, see [Reviews](#reviews) |
| `PUT /api/reviews/orders/{orderId}` | the order's CUSTOMER | 200 own review. Body `{stars, text}`. Sending it again changes it |
| `GET /api/notifications/{orderId}` | ADMIN | 200 `[{kind, subject, status, tries, createdAt, sentAt, problem}]`, see [Mails](#mails) |
| `POST /api/driver/offline` | DRIVER | 204 |
| `POST /api/driver/job/{orderId}/accept`, `/decline`, `/pickup`, `/deliver` | DRIVER | 204. Repeating is fine, except for `/decline` |

**item**: `{id, name, description, price, available}`. To add one, send `name` (1 to 120 characters) and `price`
(1 to 100,000,000); `description` (up to 500) and `available` (default true) are optional. PATCH takes any of the four.

**New order**

```json
{
  "restaurantId": "11111111-1111-1111-1111-111111111111",
  "items": [{"menuItemId": "11111111-0000-0000-0000-000000000001", "quantity": 2}],
  "deliveryAddress": "24 Hàng Bài, Hà Nội",
  "driverNote": "Blue gate",
  "expectedTotal": 145000
}
```

1 to 50 items, each with a quantity of 1 to 99. The same dish sent twice becomes one line. Address and note are up to
300 characters. `driverNote` and `expectedTotal` are optional. Prices always come from the menu; `expectedTotal` is only
compared with the result, so that nobody pays a price they have not seen.

To make trying again safe, send a header `Idempotency-Key` with a new UUID per order. If the same customer repeats a key,
they get the first order again and nothing new is ordered. If the request differs from that order, the answer is 409
`ORDER_ALREADY_PLACED` with the first order's `orderId`. The header is optional.

**order**: `{id, number, status, restaurantId, restaurantName, items: [{menuItemId, name, unitPrice, quantity, lineTotal}],
foodTotal, deliveryFee, total, deliveryAddress, driverNote, placedAt, paymentState, paymentMessage, cancelReason, deadline, canCancel,
driverName, pickedUpAt, deliveredAt, pickup: {lat, lng}, dropoff: {lat, lng}}`

- `status`: `PENDING_PAYMENT`, `WAITING_RESTAURANT`, `FINDING_DRIVER`, `CHARGING`, `CONFIRMED`, `DELIVERED`, or `CANCELLING`
  and then `CANCELLED`. While `CONFIRMED`, `pickedUpAt` tells cooking from being on the road.
- `paymentState`: `NONE`, `HOLDING`, `DECLINED`, `HELD`, `CHARGED`, `RELEASED`
- `cancelReason`: `CUSTOMER`, `NOT_PAID_IN_TIME`, `RESTAURANT_REJECTED`, `RESTAURANT_NO_ANSWER`, `NO_DRIVER`, `CHARGE_FAILED`, or null
- `deadline`: when the current step times out, or null

**paymentMethod** is the card provider's ID for a card, never a card number. The simulated provider knows `pm_card_visa`,
`pm_card_chargeDeclined`, and three for tests: `pm_sim_holdTimesOut` and `pm_sim_chargeTimesOut` move the money but lose
the first answer, and `pm_sim_chargeFails` holds but refuses the charge.

**ticket**: `{orderId, orderNumber, status, items: [{name, quantity}], driverName, answerBy, changedAt}`. It leaves the board when the
driver has the food.

**payment**: `{orderId, status, amount, attempt, tries, providerId, simulatedOperations: [{kind, amount}]}`. The operations
are what the simulated provider really did: `HOLD`, `CHARGE`, `RELEASE`, `DECLINE`. With Stripe the list is null.

**driver view**: `{status, job}`

- `status`: `OFFLINE`, `AVAILABLE`, `OFFERED`, `BUSY`
- `job`: null, or `{orderId, orderNumber, status, restaurantName, pickup, dropoff, deliveryAddress, driverNote, foodReady,
  offerExpiresAt}` with the status `OFFERED`, `ASSIGNED` or `PICKED_UP`

An offer goes to the nearest free driver within 10 km whose position is known, and lasts 30 seconds. Then, or after a decline, the next one is asked. A driver is asked at
most once per order. If nobody accepts within 10 minutes, the order is cancelled with `NO_DRIVER`. A driver who is silent for 30
seconds gets no new offers, but keeps the job they have.

**Playing many drivers:** a token of the client `driver-simulator` may name any driver with the header `X-Driver-Id: <uuid>`. For
everyone else the header means nothing.

## Follow a driver

Connect to `ws://localhost:8080/api/tracking/orders/{orderId}/live` and send `{"token": "<access token>"}` within 5 seconds.

The server then sends `{lat, lng, at}`: the last known position at once, if there is one, and every new one. `at` always goes up. This
works from `CONFIRMED` until the order is delivered. The server closes the connection with one of these codes:

| Code | Meaning | What to do |
|---|---|---|
| 1000 | The order was delivered | Stop |
| 4401 | No token in time, a bad one, or it ran out | Connect again with a new token |
| 4404 | Not your order, or not on its way. Right after the charge it can take a moment | Try again a little later while the order is `CONFIRMED` |
| other | A copy of the service stopped, or Redis did not answer | Connect again |

For tests that need one certain copy: ports 8091 and 8092 on this computer lead straight to them.

## Search

`GET /api/search?q=pho`, 1 to 100 characters. Every word must be the beginning of a word in the name or description of a restaurant or of
a dish on sale. Accents and capitals do not matter. If nothing is found, longer words with a small typing mistake count too.

**hit**: `{id, name, description, average, reviewCount, dishes: [{id, name, price}]}`, one per restaurant, at most 30. First come
restaurants that match themselves, then those with a matching dish, each group with the best rating first. `dishes` has up to 6 dishes that
match, and `average` is null before the first review. A change of a menu is found about a second later.

## Reviews

One review per delivered order. **own review**: `{orderId, restaurantId, stars, text, writtenAt}`. `stars` is null until it is written, and
then a whole number from 1 to 5. `text` is optional, up to 1000 characters. Everyone sees the review with the customer's first name.
For any other order the answer is 404 `NOT_DELIVERED`, also for about a second after the delivery.

## Mails

A customer gets a mail when the order is `CONFIRMED`, `ON_THE_WAY`, `DELIVERED` or `CANCELLED`, in that sequence. With Compose they go to
Mailpit, which shows them at <http://localhost:8025> and has [an API](https://mailpit.axllent.org/docs/api-v1/). Nothing leaves this computer.

`status` is `WAITING`, `SENT` or `FAILED`. A mail that does not go out is tried again after 1, 2, 4... seconds, at most a minute apart, for
24 hours. An address that the mail server refuses for good (5xx) is given up after 5 tries, a customer without an address at once. If
notification-service dies while it sends, the mails in its hands go out up to 2 minutes later. Mails about the same order never overtake each other.

To make Mailpit refuse: `curl -X PUT localhost:8025/api/v1/chaos -d '{"Sender": {"ErrorCode": 451, "Probability": 100}}'`.
To use another mail server, set `MAIL_HOST` and `MAIL_PORT`.

## Stuck orders

An order is stuck when it waits for a service for more than 2 minutes (`STUCK_AFTER`), when its deadline passed that long ago and nothing
happened, or when cooking and driving take more than an hour (`STUCK_AFTER_WORK`). An order that waits for a restaurant or a driver within its deadline is not.

**stuck order**: `{orderId, number, restaurantName, status, undoing, waitingSince, paymentState, why: {code, text}, canResend}`.
`undoing` is `DRIVER`, `TICKET` or `HOLD` while `CANCELLING`, or null.

| `why.code` | Meaning |
|---|---|
| `MESSAGE_NOT_SENT` | Our message is not in Kafka yet |
| `SERVICE_DOWN` | The service that has to answer is down. It gets the message when it is back |
| `PROVIDER_NO_ANSWER` | payment-service keeps asking the card provider |
| `NO_REPLY` | The service is up and has not answered. Its message may be in a `.dead` topic |
| `DEADLINE_MISSED` | order-service should have cancelled it |
| `NOT_COLLECTED`, `NOT_DELIVERED` | The kitchen or the driver takes very long |

Sending again works while `CHARGING`, `CANCELLING`, or `CONFIRMED` before the kitchen answered. Every service does a repeated command only once
and answers it again. If the first message has not left yet, nothing is added.

## Errors

`application/problem+json` with a stable `code` and a `detail` for people. The exceptions are 401 and a 403 for a missing
role: those have an empty body and a `WWW-Authenticate` header.

| Status | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | A value is missing, malformed or out of range. Fractions are rejected, not rounded |
| 401 | | No token, or not a valid one |
| 403 | `NOT_YOUR_RESTAURANT` | Someone else's restaurant |
| 404 | `RESTAURANT_NOT_FOUND`, `ITEM_NOT_FOUND`, `ORDER_NOT_FOUND`, `TICKET_NOT_FOUND`, `PAYMENT_NOT_FOUND`, `NOT_DELIVERED` | It does not exist, or the order is another customer's |
| 409 | `ITEM_UNAVAILABLE` | A dish is not on sale |
| 409 | `MENU_FULL` | A menu can have at most 200 dishes |
| 409 | `PRICE_CHANGED` | The total differs from `expectedTotal` |
| 409 | `ORDER_ALREADY_PLACED` | The idempotency key belongs to an order that differs. Has an `orderId` |
| 409 | `PAYMENT_IN_PROGRESS`, `NOT_WAITING_FOR_PAYMENT` | A card is being checked, or the order is past that step |
| 409 | `TOO_LATE_TO_CANCEL` | The charge is on its way or done |
| 409 | `TICKET_CLOSED`, `ALREADY_ACCEPTED`, `NOT_COOKING` | The ticket is in another state |
| 409 | `NOTHING_TO_SEND` | The order is not waiting for the answer to a message |
| 409 | `HAS_JOB` | The driver wants to go offline with an offer or a job |
| 409 | `OFFER_GONE` | The offer ran out, the order was cancelled, or the job is another driver's |
| 409 | `NOT_ACCEPTED`, `ALREADY_ACCEPTED`, `FOOD_NOT_READY`, `NOT_PICKED_UP` | The job is at another step |
| 422 | `RESTAURANT_NOT_FOUND`, `ITEM_NOT_ON_MENU` | The order names something that is not there |
| 503 | `RESTAURANT_SERVICE_UNAVAILABLE` | The menu could not be read. Nothing was ordered |
| 503 | `SERVICE_UNAVAILABLE` | The gateway could not reach a service, or the service could not reach its database |

## Tokens for tests

```sh
curl http://localhost:8180/realms/drop/protocol/openid-connect/token \
  -d grant_type=password -d client_id=drop-tests -d username=customer1 -d password=password
```

As the driver simulator (the secret is a demo value, in `infra/keycloak/drop-realm.json`):

```sh
curl http://localhost:8180/realms/drop/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=driver-simulator -d client_secret=driver-simulator
```

The client `drop-tests` exists only for this. The web pages use `drop-web`, with the authorization code flow and PKCE.

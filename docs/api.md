# API

Everything goes through the gateway, `http://localhost:8080`. Send the token as `Authorization: Bearer <token>`.
Amounts are whole đồng. IDs are UUIDs. Times are ISO 8601 in UTC.

| Call | Who | Success |
|---|---|---|
| `GET /api/me` | logged in | 200 `{id, username, name, roles}` |
| `GET /api/delivery-fee` | anyone | 200 `{deliveryFee}` |
| `GET /api/restaurants` | anyone | 200 `[{id, name, description}]` |
| `GET /api/restaurants/mine` | RESTAURANT | 200, same shape, only their own |
| `GET /api/restaurants/{id}/menu` | anyone | 200 `{restaurant: {id, name, description}, items: [item]}` |
| `POST /api/restaurants/{id}/menu/items` | its owner | 201 item |
| `PATCH /api/restaurants/{id}/menu/items/{itemId}` | its owner | 200 item |
| `DELETE /api/restaurants/{id}/menu/items/{itemId}` | its owner | 204 |
| `POST /api/orders` | CUSTOMER | 201 order, with a `Location` header |
| `GET /api/orders` | CUSTOMER | 200, their 50 newest: `[{id, number, status, restaurantName, total, placedAt}]` |
| `GET /api/orders/{id}` | CUSTOMER | 200 order, only their own |
| `POST /api/orders/{id}/payment` | CUSTOMER | 202 order. Body `{paymentMethod}`. The result comes later: read the order |
| `POST /api/orders/{id}/cancel` | CUSTOMER | 200 order. Repeating it is fine |
| `GET /api/restaurants/{id}/tickets` | its owner | 200 `[ticket]`: NEW, ACCEPTED, COOKING and READY, oldest first |
| `POST /api/restaurants/{id}/tickets/{orderId}/accept`, `/reject`, `/ready` | its owner | 204. Repeating it is fine |
| `GET /api/payments/{orderId}` | ADMIN | 200 payment |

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
foodTotal, deliveryFee, total, deliveryAddress, driverNote, placedAt, paymentState, paymentMessage, cancelReason, deadline, canCancel}`

- `status`: `PENDING_PAYMENT`, `WAITING_RESTAURANT`, `CHARGING`, `CONFIRMED`, or `CANCELLING` and then `CANCELLED`.
  `FINDING_DRIVER` and `DELIVERED` come in phase 3.
- `paymentState`: `NONE`, `HOLDING`, `DECLINED`, `HELD`, `CHARGED`, `RELEASED`
- `cancelReason`: `CUSTOMER`, `NOT_PAID_IN_TIME`, `RESTAURANT_REJECTED`, `RESTAURANT_NO_ANSWER`, `CHARGE_FAILED`, or null
- `deadline`: when the current step times out, or null

**paymentMethod** is the card provider's ID for a card, never a card number. The simulated provider knows `pm_card_visa`,
`pm_card_chargeDeclined`, and three for tests: `pm_sim_holdTimesOut` and `pm_sim_chargeTimesOut` move the money but lose
the first answer, and `pm_sim_chargeFails` holds but refuses the charge.

**ticket**: `{orderId, orderNumber, status, items: [{name, quantity}], answerBy, changedAt}`

**payment**: `{orderId, status, amount, attempt, tries, providerId, simulatedOperations: [{kind, amount}]}`. The operations
are what the simulated provider really did: `HOLD`, `CHARGE`, `RELEASE`, `DECLINE`. With Stripe the list is null.

## Errors

`application/problem+json` with a stable `code` and a `detail` for people. The exceptions are 401 and a 403 for a missing
role: those have an empty body and a `WWW-Authenticate` header.

| Status | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | A value is missing, malformed or out of range. Fractions are rejected, not rounded |
| 401 | | No token, or not a valid one |
| 403 | `NOT_YOUR_RESTAURANT` | Someone else's restaurant |
| 404 | `RESTAURANT_NOT_FOUND`, `ITEM_NOT_FOUND`, `ORDER_NOT_FOUND`, `TICKET_NOT_FOUND`, `PAYMENT_NOT_FOUND` | It does not exist, or the order is another customer's |
| 409 | `ITEM_UNAVAILABLE` | A dish is not on sale |
| 409 | `PRICE_CHANGED` | The total differs from `expectedTotal` |
| 409 | `ORDER_ALREADY_PLACED` | The idempotency key belongs to an order that differs. Has an `orderId` |
| 409 | `PAYMENT_IN_PROGRESS`, `NOT_WAITING_FOR_PAYMENT` | A card is being checked, or the order is past that step |
| 409 | `TOO_LATE_TO_CANCEL` | The charge is on its way or done |
| 409 | `TICKET_CLOSED`, `ALREADY_ACCEPTED`, `NOT_COOKING` | The ticket is in another state |
| 422 | `RESTAURANT_NOT_FOUND`, `ITEM_NOT_ON_MENU` | The order names something that is not there |
| 503 | `RESTAURANT_SERVICE_UNAVAILABLE` | The menu could not be read. Nothing was ordered |
| 503 | `SERVICE_UNAVAILABLE` | The gateway could not reach a service |

## Tokens for tests

```sh
curl http://localhost:8180/realms/drop/protocol/openid-connect/token \
  -d grant_type=password -d client_id=drop-tests -d username=customer1 -d password=password
```

The client `drop-tests` exists only for this. The web pages use `drop-web`, with the authorization code flow and PKCE.

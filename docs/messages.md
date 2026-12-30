# Messages

JSON over Kafka. The classes are in `messages/`. Every message has a `type`, and an `orderId` or a `restaurantId`.

- **Key:** that ID, so that one topic delivers the messages about one order or restaurant in sequence.
- **Header `message-id`:** a UUID. A service that has seen it skips the message.
- **Header `traceparent`:** the trace that the message belongs to, in the W3C format. The reader continues it.
- **From this computer:** `localhost:9094`.

| Topic | Written by | Read by | Types and extra fields |
|---|---|---|---|
| `payment.commands` | order | payment | `AuthorizePayment` {attempt, amount, paymentMethod}, `CapturePayment`, `CancelAuthorization` |
| `restaurant.commands` | order | restaurant | `RequestAcceptance` {orderNumber, restaurantId, items: [{name, quantity}], answerBy}, `StartCooking` {driverName}, `CancelTicket` |
| `delivery.commands` | order | delivery | `AssignDriver` {orderNumber, restaurantName, pickup: {lat, lng}, dropoff: {lat, lng}, deliveryAddress, driverNote}, `ReleaseDriver` |
| `order.replies` | payment, restaurant, delivery | order | `PaymentAuthorized` {attempt}, `PaymentDeclined` {attempt, reason}, `PaymentCaptured`, `CaptureFailed` {reason}, `AuthorizationCancelled`, `RestaurantAccepted`, `RestaurantRejected`, `CookingStarted`, `TicketCancelled`, `DriverAssigned` {driverId, driverName}, `DriverReleased` |
| `order.events` | order | tracking, notification, review | `OrderConfirmed` {customerId, driverId, details}, `OrderOnTheWay` {customerId, at, details}, `OrderDelivered` {customerId, at, details}, `OrderCancelled` {customerId, reason, details} |
| `restaurant.events` | restaurant | delivery, search | `FoodReady`, `MenuChanged` {restaurantId, version, name, description, dishes: [{id, name, description, price, available}]} |
| `review.events` | review | search | `RatingChanged` {restaurantId, version, average, count} |
| `delivery.events` | delivery | order, restaurant | `OrderPickedUp` {at}, `DeliveryCompleted` {at} |

**details**: `{number, restaurantId, restaurantName, total, driverName}`, so that a reader need not ask order-service.

`MenuChanged` and `RatingChanged` carry the whole state. The higher `version` is the newer one. restaurant-service also announces every menu
when it starts.

`CookingStarted` answers every `StartCooking`, also a repeated one. It only tells order-service that the kitchen knows.

Positions of drivers do not go through Kafka. They are in Redis only.

A message that fails is tried again after 1, 2, 4 and 8 seconds. Then it goes to the same topic with `.dead` at the end, and
the log says `ALERT`. A message that cannot be read goes there at once. While a database is away, messages wait.

To see them all:

```sh
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --from-beginning --include '.*(commands|replies|events)' --property print.headers=true --property print.key=true
```

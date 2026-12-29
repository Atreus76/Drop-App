# Messages

JSON over Kafka. The classes are in `messages/`. Every message has a `type` and an `orderId`.

- **Key:** the order ID, so that one topic delivers the messages of one order in sequence.
- **Header `message-id`:** a UUID. A service that has seen it skips the message.
- **From this computer:** `localhost:9094`.

| Topic | Written by | Read by | Types and extra fields |
|---|---|---|---|
| `payment.commands` | order | payment | `AuthorizePayment` {attempt, amount, paymentMethod}, `CapturePayment`, `CancelAuthorization` |
| `restaurant.commands` | order | restaurant | `RequestAcceptance` {orderNumber, restaurantId, items: [{name, quantity}], answerBy}, `StartCooking`, `CancelTicket` |
| `order.replies` | payment, restaurant | order | `PaymentAuthorized` {attempt}, `PaymentDeclined` {attempt, reason}, `PaymentCaptured`, `CaptureFailed` {reason}, `AuthorizationCancelled`, `RestaurantAccepted`, `RestaurantRejected`, `TicketCancelled` |
| `order.events` | order | nobody yet | `OrderConfirmed` {customerId}, `OrderCancelled` {customerId, reason} |
| `restaurant.events` | restaurant | nobody yet | `FoodReady` |

A message that fails is tried again after 1, 2, 4 and 8 seconds. Then it goes to the same topic with `.dead` at the end, and
the log says `ALERT`. A message that cannot be read goes there at once. While a database is away, messages wait.

To see them all:

```sh
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --from-beginning --include '.*(commands|replies|events)' --property print.headers=true --property print.key=true
```

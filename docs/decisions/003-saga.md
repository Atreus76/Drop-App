# 3. The saga: one leader, one row per order

**Chose:** order-service leads each order through its steps (`OrderSaga`). The state is the row in `orders`. Every event is one
transaction: lock the row, check that the event fits the current step, change the row, save the next command.

| Now | Event | Next | Command |
|---|---|---|---|
| `PENDING_PAYMENT` | customer pays | same | `AuthorizePayment` |
| `PENDING_PAYMENT` | `PaymentDeclined` | same, another card is possible | |
| `PENDING_PAYMENT` | `PaymentAuthorized` | `WAITING_RESTAURANT` | `RequestAcceptance` |
| `WAITING_RESTAURANT` | `RestaurantAccepted` | `FINDING_DRIVER` | `AssignDriver` |
| `FINDING_DRIVER` | `DriverAssigned` | `CHARGING` | `CapturePayment` |
| `CHARGING` | `PaymentCaptured` | `CONFIRMED` | `StartCooking` |
| before `CHARGING` | cancel, "no", or time is up | `CANCELLING` | undo |
| `CHARGING` | `CaptureFailed` | `CANCELLING` | undo |
| `CONFIRMED` | `DeliveryCompleted` | `DELIVERED` | |
| `CANCELLING` | `DriverReleased`, then `TicketCancelled`, then `AuthorizationCancelled` | `CANCELLED` | |

**Added to the plan:** the status `CHARGING`. Between asking for the charge and hearing the result, the money may or may not have
moved. Without a status of its own, a customer could cancel in that gap and still be charged.

**Rejected:**
- *Services that react to each other's events, without a leader.* Fewer messages, but no single place shows where an order is, and
  undoing in reverse order becomes very hard to follow.
- *A saga engine such as Temporal.* The plan says to build this by hand first.
- *Timers in memory.* A restart would lose them. The deadline is a column, and `DeadlineWatcher` looks twice a second.

**Costs:** order-service must know every step, and each new step changes `OrderSaga`.

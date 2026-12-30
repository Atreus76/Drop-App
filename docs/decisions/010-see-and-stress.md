# 10. See what happens, and find the limit

**Chose:** OpenTelemetry in every service, a second Compose file that collects it, a list of stuck orders in order-service, and a load test
of whole orders. The result of the test is in [load-test](../../load-test/README.md).

**A trace has to survive the outbox.** The request that causes a message is over before the message is sent, so the trace would end there.
Each outbox row therefore keeps the trace it belongs to, and the message carries it on. Payments and mails do the same, because workers
handle them later. So even an order that waited for a crashed service stays one trace.

**One press, one trace.** An order is several traces: the customer pays, the restaurant accepts, the driver delivers. One trace for the whole order would
stay open for an hour. All of them have the tag `order.id`, so one search finds them.

**No IDs in metrics.** Each value of a label is a series of its own, and an order ID would create one per order. IDs belong in traces. Traces
hold no tokens, addresses or cards.

**The services send, nobody fetches.** Metrics go to Prometheus over the same protocol as traces. No service needs an open page with its numbers, and
a second copy shows up by itself. When the collectors are off, orders go on, and the services only write a warning to their log.

**Polls are counted but not traced.** Phones ask "anything new?" every 3 seconds. Those traces would bury the rest.

**Stuck orders come from the order's own database.** Which orders are stuck is one query, so the list works when everything else is down.
Only for the reason does it ask others: is the service up, and how often did the card provider get asked.

**`CookingStarted` is new.** `StartCooking` was the only command without an answer. If it got lost, the customer had paid and the kitchen never knew,
and nobody could see it.

**An admin can send a command again, and nothing else.** Every command was already safe to repeat (decision 4). Skipping a step or setting a status by hand would
not be: the other services would not know.

**Rejected:**
- *One image with everything (Grafana's LGTM).* 3.8 GB to download.
- *A saga table with a history of steps.* The trace shows it already.
- *A button that refunds.* The design shows one. A refund is a new step with its own failures, in payment-service and at Stripe, and not part of this phase.

**Costs and limits:**
- About 1 GB of memory when the second Compose file is used. Traces are kept in memory and are gone after a restart.
- An order that waits for the first hold cannot be sent again, because the message carries the card's ID, and we do not keep that.
- The list shows at most 100 orders. It asks payment-service about the first 20 only.
- Nobody is told when an order gets stuck. The dashboard turns red, but someone has to look.

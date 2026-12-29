# 8. Live tracking: fast and slightly wrong

**Chose:** tracking-service keeps only the latest position of each driver, in Redis, and pushes it to the customer over a WebSocket.
Nothing goes to PostgreSQL or Kafka. A lost position is replaced 3 seconds later.

**Two copies.** A driver reports to one copy, and the customer may be connected to the other. So every position of a driver with an
order goes through Redis Pub/Sub to all copies, and each passes it on to its own customers. When a copy dies, the page connects again
and lands on the other one, in about 2 seconds.

**Who may follow whom.** order-service says so in `OrderConfirmed` (order, customer, driver). tracking-service keeps that in Redis until
`OrderDelivered`. Then the connection is closed and the driver's positions no longer go to that order, so nobody can follow a driver to
the next customer. Without a known order nothing is shown: a mistake hides a driver, and never exposes one.

**The login on a WebSocket.** A browser cannot send the `Authorization` header with it. The token is the first message. In the address it
would end up in log files. The connection closes when the token runs out, and the page connects again with a new one.

**Near is not the same as free.** tracking-service answers "who is within 10 km and reported in the last 30 seconds". Whether a driver is
free is still decided by one SQL statement in delivery-service. A wrong or old answer from Redis costs a second, never a double job.

**When it is down:** delivery-service gives up after a second at most, stops asking for a while (circuit breaker), and searches again
until the order's deadline. Drivers who have a job don't need it, so their deliveries go on. The customer still sees the status.

**Finding Redis again.** The Redis client remembered the address of Redis for 10 minutes and waited up to 30 seconds between tries. After
a restart of all containers, Redis had a new address and tracking was gone until someone restarted it. The tester found this. Now the
client asks Java for the address, which remembers it for one second, and tries once a second (`RedisConfig`).

**Rejected:**
- *Asking order-service on every connection who may follow.* One more service that must be up while a customer watches.
- *One Pub/Sub channel per order.* Less traffic between the copies, but subscriptions to manage. Worth it with thousands of deliveries.
- *Plain requests every 3 seconds.* Simpler, but each one asks for something that mostly has not changed, and the plan wants WebSockets.

**Costs and limits:**
- Redis writes its log to disk once a second. If it loses that log, customers with an order on its way see no driver until the next
  order. The deliveries themselves are not affected.
- `/internal/nearest-drivers` has no login. The gateway does not forward it, and Compose opens the two copies only to this computer.
- Only the 500 nearest drivers are looked at.
- The streets on the map are a pattern. Restaurant, customer and driver are in their true positions to each other.

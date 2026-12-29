# 2. An order copies names and prices

**Chose:** order-service reads the menu once, over REST, when the order is placed, and stores copies of the restaurant
name, dish names and prices. If the customer saw a different total, the order is refused so that they can look again.

**Rejected:**
- *Storing only dish IDs.* Old orders would change with the menu.
- *Taking prices from the page.* The customer could edit them.
- *Keeping a copy of all menus in order-service, updated by events.* Orders would work while restaurant-service is down,
  but it needs Kafka and gives slightly old prices. Worth another look when `MenuChanged` exists.

**Costs:** no new orders while restaurant-service is down. The call has short timeouts and a circuit breaker, so the
customer gets a clear answer within about 3 seconds, and at once when failures repeat.

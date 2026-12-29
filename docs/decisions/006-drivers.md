# 6. Drivers: offer, wait, offer to the next one

**Chose:** delivery-service offers a job to one driver at a time, nearest first, and waits 30 seconds for each. order-service holds
the 10-minute clock for the whole search. The charge comes after a driver has said yes.

**One driver, one job.** The claim is a single statement:

```sql
UPDATE driver SET status = 'OFFERED', order_id = ? WHERE id = ? AND status = 'AVAILABLE'
```

When many orders want the same driver, PostgreSQL lets one of them change the row. The others change no row, and try the next driver.
A unique `order_id` also makes sure that one order never holds two drivers.

**Accept and cancel at the same moment.** Every change locks the row in `delivery` first, so one of the two is always handled before
the other:
- Cancel first: the driver gets `OFFER_GONE`.
- Accept first: `DriverAssigned` reaches a saga that is already undoing, and is ignored. The `ReleaseDriver` that the cancel sent
  is behind it, and frees the driver.
- `ReleaseDriver` overtakes `AssignDriver`: a row with status `RELEASED` is saved, so the late request finds nothing to do.

**A driver is asked once per order.** If only drivers who said no are left, the search waits for newcomers until time is up. Asking
again and again would annoy drivers.

**A silent driver** (30 seconds without a position) gets no new offers, but keeps the job they have. Going offline with a job is refused.

**The simulator uses the same API as a real driver.** Its login may name the driver it plays, in `X-Driver-Id`. Without that, 100
drivers would need 100 Keycloak users. Everyone else who sends the header stays themselves.

**Rejected:**
- *Offering to several drivers at once.* Faster, but most of them would lose the race after pressing "accept".
- *PostGIS.* Sorting some hundred drivers in one city needs only Pythagoras.
- *A lock in Redis.* One more system, and the database already gives the guarantee.

**Costs and limits:**
- A driver who accepts and then disappears for good keeps the order. An admin will need a way to give it to someone else (not in the plan).
- Addresses are not looked up on a map. Each address gets a made-up point 0.5 to 2 km from the restaurant, always the same one.
- The driver reports positions straight to delivery-service. That moves to tracking-service in phase 4.

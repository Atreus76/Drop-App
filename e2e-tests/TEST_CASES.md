# Test cases: phases 0 to 7

These tests treat the platform as a black box. They call the gateway of the running
Docker Compose stack, as a real client would, and never a service directly (except to
prove that this is not possible).

"Source" says why a case exists:

- **Plan**: written in the architecture and plan, or shown on a screen.
- **Tester**: a gap the tester filled in. If the product should behave differently, change the case.

"How" is `auto` (runs in this module) or `check` (done by hand at each handover).

## Phase 0: Foundation

Done when: *you log in and reach the service through the gateway.*

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P0-01 | Log in as each role, call `/api/me` through the gateway | 200, with that person's username and role | Plan | auto |
| P0-02 | Call `/api/me` with no token | 401 | Plan | auto |
| P0-03 | Call `/api/me` with a random string as token | 401 | Tester | auto |
| P0-04 | Change the role inside a valid token, keep the signature | 401 | Tester | auto |
| P0-05 | Send an unsigned token (`alg: none`) | 401 | Tester | auto |
| P0-06 | Log in with a wrong password | No token | Plan | auto |
| P0-07 | Call an unknown path with a valid token | 404, no stack trace in the body | Tester | auto |
| P0-08 | Roles CUSTOMER, RESTAURANT, DRIVER and ADMIN exist in Keycloak | Each test user carries exactly its own role | Plan | auto |
| P0-09 | One database and one login per service | A service's login cannot connect to another service's database | Plan | check |
| P0-10 | Start from an empty machine: `docker compose up` with no volumes | Every container is healthy, no manual Keycloak steps | Plan | check |
| P0-11 | Restart the stack | Users and data are still there | Tester | check |
| P0-12 | The build runs a Testcontainers test on every push | The workflow exists and `mvn verify` passes on a clean clone | Plan | check |
| P0-13 | Call a service without going through the gateway, with no token | Not reachable, or 401 | Tester | check |
| P0-14 | No real secrets are committed | Only local development passwords | Tester | check |

## Phase 1: Menu and order

Done when: *a customer places an order, and later menu changes do not alter it.*

### Menu

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P1-01 | Anyone, logged in or not, reads the restaurants and a menu | Name, description, price and availability of each dish | Plan | auto |
| P1-02 | Owner adds a dish | Customers see it on the menu | Plan | auto |
| P1-03 | Owner changes a price | Customers see the new price | Plan | auto |
| P1-04 | Owner takes a dish off sale | Customers cannot order it | Plan | auto |
| P1-05 | Customer, driver, or nobody edits a menu | 403, 403, 401; menu unchanged | Plan | auto |
| P1-06 | Owner edits another owner's menu | 403 or 404; menu unchanged | Plan | auto |
| P1-07 | Dish with a negative price, a fraction of a đồng, or a blank name | 400; menu unchanged | Tester | auto |
| P1-08 | Vietnamese names (`Phở bò tái`) | Come back exactly as sent | Plan | auto |

### Order

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P1-20 | Order 2 × 65,000 and 1 × 45,000 | Food 175,000, delivery 15,000, total 190,000 | Plan | auto |
| P1-21 | **Price of an ordered dish changes** | The old order keeps its price and total | Plan | auto |
| P1-22 | **Ordered dish is renamed** | The old order keeps its name | Plan | auto |
| P1-23 | **Ordered dish is deleted** | The old order is still readable and complete | Plan | auto |
| P1-24 | A new order after the price change | Uses the new price | Plan | auto |
| P1-25 | Request carries its own prices and total | Ignored or 400; the menu price is always used | Tester | auto |
| P1-26 | Customer opens another customer's order | 403 or 404, and it is not in their list | Tester | auto |
| P1-27 | Empty order; quantity 0 or -1 | 400, no order created | Tester | auto |
| P1-28 | Unknown dish, dish off sale, dish of another restaurant | 4xx, no order created | Tester | auto |
| P1-29 | Unknown restaurant | 4xx, no order created | Tester | auto |
| P1-30 | No delivery address | 400 | Plan | auto |
| P1-31 | Restaurant, driver, or nobody places an order | 403, 403, 401 | Plan | auto |
| P1-32 | Order id that does not exist, or is not a valid id | 404; 400 or 404, never 500 | Tester | auto |
| P1-33 | restaurant-service is down | Clear 503 in under 10 seconds, no order saved; works again after it returns | Plan | auto |
| P1-34 | restaurant-service is down | Existing orders are still readable | Plan | auto |
| P1-35 | Very large quantity | 400; the total never overflows into a wrong amount | Tester | auto |
| P1-36 | Price changes between the basket and the order | 409, no order created, so the customer never pays a total they did not see | Tester | auto |
| P1-37 | Two people edit different fields of one dish at the same moment | A confirmed edit is never undone (a 409 for one of them is fine) | Tester | auto |
| P1-38 | Text with a NUL character in a dish or an address | 400, not 500 | Tester | auto |
### Repeated orders

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P1-39 | The same order is sent 8 times at once with one idempotency key | One order; everyone gets that order | Tester | auto |
| P1-40 | The same key is sent with a different order | 409 or 422, so nobody believes that the change was accepted | Tester | auto |

### Web pages

These run in a real browser: `web/web.test.cjs`.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| W1-01 | Order from menu to confirmation, logging in on the way | Basket survives the login; the order page is right, also after the dish changes | Plan | auto |
| W1-02 | The price changes during checkout | Nothing is ordered; the customer is told and sees the new total | Tester | auto |
| W1-03 | Double click on "Place order" | One order | Tester | auto |
| W1-04 | The answer gets lost; the customer corrects the address and tries again | One order, and the customer knows which address it goes to | Tester | auto |
| W1-05 | Choosing a dish from a second restaurant | The first basket is not emptied without a word | Tester | auto |
| W1-06 | Owner changes prices and availability, adds a dish, types wrong prices | Correct changes are saved, wrong ones explained | Plan | auto |
| W1-07 | A dish name contains HTML | Shown as text | Tester | auto |
| W1-08 | Log out, then log in again | The password is asked again | Tester | auto |
| W1-09 | Every page on a phone (375 wide) | No sideways scrolling | Tester | auto |

## Phase 2: First saga

Done when: *the restaurant, Stripe, duplicate-message and crash tests pass.*

There are no drivers yet, so the card is charged as soon as the restaurant accepts.
Deadlines are configuration; the tests run with a few seconds instead of 5 minutes.
"Fake Stripe" is a small server that remembers holds, charges and idempotency keys, and can be told to misbehave.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P2-01 | Order, card hold, restaurant accepts | Order CONFIRMED, one charge of exactly the order total, one StartCooking | Plan | auto |
| P2-02 | **Restaurant never answers** | After the deadline: hold released, order CANCELLED, nothing charged | Plan | auto |
| P2-03 | Restaurant rejects | Hold released, order CANCELLED, nothing charged | Plan | auto |
| P2-04 | Card is declined | Order CANCELLED; the restaurant is never asked | Plan | auto |
| P2-05 | **Stripe times out while charging**, but did charge | Asked again with the same idempotency key; exactly one charge, order CONFIRMED | Plan | auto |
| P2-06 | Stripe times out while charging, and did not charge | Asked again; exactly one charge, order CONFIRMED | Plan | auto |
| P2-07 | Stripe times out while placing the hold | Exactly one hold | Tester | auto |
| P2-08 | **Kafka delivers `CapturePayment` twice** (same message ID) | One charge | Plan | auto |
| P2-09 | Every other command and reply is delivered twice | Same final state, no second hold, ticket or charge | Plan | auto |
| P2-10 | **order-service is killed** at each step of the saga, then restarted | Continues from the saved step to the same end; one charge | Plan | auto |
| P2-11 | order-service is down when the deadline passes | The order is cancelled after the restart | Plan | auto |
| P2-12 | payment-service is killed between the Stripe call and its reply | One charge, order CONFIRMED | Tester | auto |
| P2-13 | **restaurant-service is down after the charge** | Order stays CONFIRMED; StartCooking arrives when it returns | Plan | auto |
| P2-14 | Kafka is down when an order is placed | Order accepted, saga runs when Kafka returns (outbox) | Plan | auto |
| P2-15 | Customer cancels before the charge | Hold released, ticket cancelled, order CANCELLED | Plan | auto |
| P2-16 | Customer cancels after the charge | Refused; order unchanged | Plan | auto |
| P2-17 | Customer cancels at the moment the restaurant accepts, many rounds | Either CONFIRMED and charged, or CANCELLED and not charged. Never a mix | Tester | auto |
| P2-18 | A card hold succeeds after the order was cancelled | The late hold is released | Plan | auto |
| P2-19 | Restaurant accepts after the deadline | Refused or ignored; the order stays CANCELLED, nothing charged | Plan | auto |
| P2-20 | An undo command arrives twice, or with nothing to undo | No error, same state | Plan | auto |
| P2-21 | A message that can never be processed | A few tries, then the dead-letter topic; later orders still go through | Plan | auto |
| P2-22 | The same order request is sent twice with one idempotency key | One order, one hold; both answers show the same order | Tester | auto |
| P2-23 | Owner answers a ticket of another restaurant | 403 or 404; order unchanged | Tester | auto |
| P2-24 | Stripe charges, answers 500, and repeats that 500 for the same key ([documented](https://docs.stripe.com/api/idempotent_requests)) | The payment itself is looked up; order CONFIRMED, one charge | Tester | auto |
| P2-25 | The hold works and the bank refuses the charge | Order CANCELLED, hold released, no cooking | Tester | auto |
| P2-26 | A stray CancelAuthorization arrives after the charge | Nothing changes | Tester | auto |
| P2-27 | "Pay" is sent 6 times at once | One hold | Tester | auto |
| P2-28 | PostgreSQL restarts in the middle of an order | The order goes on | Tester | auto |
| P2-29 | Stripe answers 429 (too busy) | Asked again; one charge | Tester | auto |
| P2-30 | Stripe releases the hold, but the answer is lost or a repeated 500 | Order CANCELLED, one release | Tester | auto |
| P2-31 | Stripe answers 500 to the charge and did nothing; it repeats that 500 for the same key | Asked again with a new key; one charge | Tester | auto |
| W2-01 | In the browser: the customer watches while the restaurant accepts and cooks | The page follows by itself | Plan | auto |
| W2-02 | In the browser: a wrong number, a declined card, a good card, then cancel | Each is explained; nothing charged | Plan | auto |
| W2-03 | In the browser: the restaurant rejects | The customer is told that nothing was charged | Plan | auto |
| W2-04 | The restaurant accepts an order that was just cancelled, on a bad connection | The restaurant is told; no script error | Tester | auto |
| W2-05 | The order board on a phone | No sideways scrolling | Tester | auto |
| W2-06 | A slow press on a button of the board | Counts, although the board refreshes | Tester | auto |

After every case, one check covers all orders of the test run: charged exactly once if and only if the order is
CONFIRMED or DELIVERED, and no hold is left open on a CANCELLED order.

## Phase 3: Drivers

Done when: *the driver tests pass with 100 simulated drivers.*

The card is now charged after a driver is found. Tests that need one certain driver stop the `driver-simulator`
container and play the drivers themselves.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P3-01 | Order, accept, driver accepts, food ready, pick up, deliver | FINDING_DRIVER, CHARGING, CONFIRMED, DELIVERED; charged only after the driver accepted; the driver is free again | Plan | auto |
| P3-02 | Several drivers at different distances | The nearest one gets the offer first | Plan | auto |
| P3-03 | The nearest driver declines | The next one gets the offer; a driver is asked at most once per order | Plan | auto |
| P3-04 | A driver does not answer the offer | After OFFER_TIME the next one gets it; a late accept gives 409 | Plan | auto |
| P3-05 | **No driver accepts** | After DRIVER_DEADLINE: ticket cancelled, hold released, order CANCELLED (NO_DRIVER), nothing charged | Plan | auto |
| P3-06 | No driver is online, and one comes online before the deadline | That driver gets the offer | Plan | auto |
| P3-07 | **A driver accepts just after the order was cancelled** | Refused, or undone; the driver is free and takes another job | Plan | auto |
| P3-08 | The driver accepts at the moment the customer cancels, many rounds | CONFIRMED and charged with the driver busy, or CANCELLED, not charged, with the driver free. Never a mix | Tester | auto |
| P3-09 | **Two orders want the same driver** | One gets the driver, the other is offered to someone else | Plan | auto |
| P3-10 | 20 orders at once, 5 drivers | No driver ever has two jobs; every order is served or cancelled in time | Plan | auto |
| P3-11 | The bank refuses the charge after a driver accepted | Undone in the order driver, ticket, hold; the driver is free | Plan | auto |
| P3-12 | A driver is silent for longer than DRIVER_SILENCE | Gets no new offers; a busy driver keeps the job and can still finish it | Plan | auto |
| P3-13 | A driver goes offline with an offer open, or with a job | Refused with 409 HAS_JOB; nothing changes | Tester | auto |
| P3-14 | Pick up before the food is ready, deliver before the pick-up | 409; nothing changes | Plan | auto |
| P3-15 | Every driver step is sent twice | Same result, one DeliveryCompleted | Tester | auto |
| P3-16 | A driver acts on another driver's job | 403, 404 or 409; nothing changes | Tester | auto |
| P3-17 | A normal driver, a customer or an owner sends `X-Driver-Id` | The header is ignored or refused: only the simulator may name a driver | Tester | auto |
| P3-18 | Positions outside the world, missing, or not numbers | 400 | Tester | auto |
| P3-19 | **delivery-service is killed** while orders look for a driver | Continues; no driver stays OFFERED or BUSY without an order | Plan | auto |
| P3-20 | order-service is killed between DriverAssigned and the charge | Continues; one charge | Plan | auto |
| P3-21 | delivery-service is down when the restaurant accepts | The order waits in FINDING_DRIVER and goes on when it returns, or is cancelled at the deadline | Plan | auto |
| P3-22 | Every delivery command, reply and event is delivered twice, also later with new IDs | Same final state, one driver per order | Plan | auto |
| P3-23 | A stray ReleaseDriver after the pick-up | Put aside in `delivery.commands.dead`; the driver keeps the job and can deliver | Tester | auto |
| P3-24 | 100 simulated drivers, 50 orders within a few seconds, everything accepted | All DELIVERED; the money check below holds; all drivers end AVAILABLE | Plan | auto |
| P3-25 | All failure tests of phase 2 again, with the driver step in between | Same results | Plan | auto |
| P3-26 | Postgres and Kafka restart together, 12 times | Every service still answers (D9: they froze on virtual threads) | Tester | check |
| P3-27 | 120 drivers next to the restaurant go home; one free driver is 3 km away | The free driver gets the offer and delivers (D18: the search saw only the 100 nearest, all silent, and gave up) | Tester | auto |
| W3-01 | In the browser: the customer follows an order until it is delivered | Shows the driver's name, the pick-up and the delivery without a reload | Plan | auto |
| W3-02 | A customer opens the driver page | Told that it is for drivers; no link to it | Tester | auto |

After every case: the money check of phase 2, and each driver is BUSY exactly when they have an order that is
CHARGING or CONFIRMED.

## Phase 4: Live tracking

Done when: *works with two copies of tracking-service running.*

Written before the handover, from the plan alone. Paths, settings and error codes follow the implementer's contract.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P4-01 | A driver with a job moves; the customer of that order is connected | The new position arrives without asking, within a few seconds | Plan | auto |
| P4-02 | **Two copies run**; driver and customer are on different ones, both ways round | Every position still arrives, once | Plan | auto |
| P4-03 | One of the two copies is killed while a customer is connected to it | The page connects again to the other copy and positions go on | Plan | auto |
| P4-04 | The customer connects when the driver has already reported and then stands still | The latest position arrives at once | Tester | auto |
| P4-05 | Another customer, a restaurant, a driver, nobody, or a bad or expired token connects to this order | Refused; not one position is received | Tester | auto |
| P4-06 | Two orders with two drivers at the same time | Each customer sees only their own driver | Tester | auto |
| P4-07 | Before a driver has accepted, and after the order is delivered or cancelled | No positions; the customer cannot follow the driver to the next job | Tester | auto |
| P4-08 | The driver who finished takes a job for someone else, while the first customer stays connected | The first customer receives nothing more | Tester | auto |
| P4-09 | A driver sends a position for another driver, or a customer sends one | Refused; nothing changes | Tester | auto |
| P4-10 | Positions outside the world, missing, or not numbers | 400; the last good one stays | Tester | auto |
| P4-11 | Broken, huge or unexpected messages on the customer's WebSocket | That connection may close; the others go on | Tester | auto |
| P4-12 | Several drivers at different distances, positions reported to tracking-service | The nearest online driver gets the offer | Plan | auto |
| P4-13 | A driver is silent for longer than DRIVER_SILENCE | Not offered new jobs; an assigned job can still be finished | Plan | auto |
| P4-14 | Redis still lists a driver as near, but the driver is busy or offline in delivery-service | Never gets a second job: Redis is not trusted for this | Plan | auto |
| P4-15 | **tracking-service is down** (all copies) when the restaurant accepts | The order waits in FINDING_DRIVER; it goes on when tracking returns, or is cancelled at the deadline with the hold released | Plan | auto |
| P4-16 | **tracking-service is down** during assigned deliveries | Pick-up and delivery still work; the order becomes DELIVERED | Plan | auto |
| P4-17 | Redis is down, then empty after a restart | As P4-15 and P4-16; positions are back after the next report | Tester | auto |
| P4-18 | tracking-service answers very slowly | delivery-service gives up quickly and other calls stay fast | Plan | auto |
| P4-19 | Positions are sent for a while; look into PostgreSQL and Kafka | None are stored there | Plan | check |
| P4-20 | 100 simulated drivers, 50 orders, two copies, one is restarted on the way | All DELIVERED; the money and driver checks hold | Plan | auto |
| P4-21 | All tests of phase 0 to 3 again | Same results | Plan | auto |
| P4-22 | Postgres, Kafka and Redis restart several times | Every service still answers | Tester | check |
| P4-23 | Redis comes back under another network address | Both copies find it again by themselves (D11) | Tester | auto |
| W4-01 | In the browser: the customer follows the driver on the map | The marker moves without a reload; restaurant and address are shown | Plan | auto |
| W4-02 | The connection drops for a while | The page says so or recovers by itself, and the status stays correct | Tester | auto |
| W4-03 | tracking-service is down | The order page still works, without a map position and without a script error | Tester | auto |
| W4-04 | The map on a phone | No sideways scrolling | Tester | auto |
| W4-05 | The connection goes silent without closing | The page says so or connects again (D10) | Tester | auto |
| W4-06 | The login token runs out while the customer watches | The page connects again with a new token | Tester | auto |
| W4-07 | The driver's phone goes silent, and comes back | The page says so until a newer position arrives | Tester | auto |

After every case: the money check of phase 2 and the driver check of phase 3.

## Phase 5: Side services

Done when: *stopping any of them does not stop an order.*

Written before the handover. The plan names notification, search and reviews, but describes only notification.
The cases for search and reviews are therefore the tester's reading and follow the implementer's contract.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P5-01 | An order is confirmed, picked up and delivered; another is cancelled | The right customer gets one mail for each, in that sequence, with the right order, amount and reason | Plan | auto |
| P5-02 | **notification-service is down** while orders are placed, delivered and cancelled | Orders are not affected; every message goes out after it returns, once | Plan | auto |
| P5-03 | **The mail server is slow, or does not answer** | No order takes longer; the messages go out later | Plan | auto |
| P5-04 | The mail server refuses for a while, then works | Tried again; one message in the end | Plan | auto |
| P5-05 | One address is always refused | Put aside after some tries; messages to others go on | Plan | auto |
| P5-06 | notification-service is killed while it is sending | Nothing is lost. At most the message in hand is sent twice | Plan | auto |
| P5-07 | Every event arrives twice, also with a restart in between | One message each | Plan | auto |
| P5-08 | Names and dishes with accents, HTML or line breaks | Shown as text; no extra header and no script in the mail | Tester | auto |
| P5-09 | A customer asks for the messages of another, if they can be read in the app | Refused | Tester | auto |
| P5-10 | Search for a dish and for a restaurant, with and without accents, in capitals, in part, with a small typo | Found: "pho" finds "Phở" | Tester | auto |
| P5-11 | A dish is added, renamed, priced anew, taken off sale or deleted | Search follows within seconds | Tester | auto |
| P5-12 | Empty, very long, one-letter and special input (`%`, `_`, `'`, `\`, NUL) | A result or a 400, never a 500, and no wildcard effect | Tester | auto |
| P5-13 | **Search is down** | Menus open and orders are placed; the page says that search is not available | Plan | auto |
| P5-14 | The menu changes while search is down | Search is right again after it returns | Plan | auto |
| P5-15 | Menu events arrive twice, or an old one arrives after a new one | The newest state stays | Tester | auto |
| P5-16 | A customer reviews a delivered order | Saved; the restaurant's rating follows | Tester | auto |
| P5-17 | A review before delivery, of a cancelled order, or of someone else's order; by an owner or nobody | Refused | Tester | auto |
| P5-18 | The same order is reviewed again, also at the same moment | The review is changed; one review counts | Tester | auto |
| P5-19 | Ratings of 0, 6, 4.5 or none; text too long, blank, or with HTML | 400, or shown as text | Tester | auto |
| P5-20 | The average of several reviews, also written at the same moment | Exact; no review is lost | Tester | auto |
| P5-21 | **Reviews are down** | Menus, orders and deliveries go on; an order delivered meanwhile can be reviewed later | Plan | auto |
| P5-22 | **All side services are down together** during 50 orders with 100 drivers | All DELIVERED; the money and driver checks hold | Plan | auto |
| P5-23 | Postgres, Kafka and Redis restart together several times, also under new addresses | Every service still answers and catches up | Tester | check |
| P5-24 | Keycloak, which knows the mail addresses, is down when a mail is due | The mail waits and goes out later, once | Tester | auto |
| P5-25 | All tests of phase 0 to 4 again | Same results | Plan | auto |
| P5-26 | A menu with 200 dishes of the largest size | The 201st is refused; other orders are not held up; search follows | Tester | auto |
| W5-01 | In the browser: search, open the restaurant, order | Works, also on a phone | Tester | auto |
| W5-02 | In the browser: review a delivered order | The stars and the text appear at the restaurant; a script in the text does not run | Tester | auto |
| W5-03 | Each side service is down while a customer orders in the browser | The order works; no script error and no endless waiting | Plan | auto |

## Phase 6: See and stress

Done when: *you can name the first part to slow down, and why.*

Written before the handover, from one line of the plan: "Traces, metrics, a list of stuck sagas, load test".
The names of pages, metrics and limits follow the implementer's contract.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P6-01 | One order from placing to delivery, looked up by its order | One trace leads through the gateway, order, payment, restaurant and delivery services, also across Kafka and the outbox | Plan | auto |
| P6-02 | A command is sent again after a crash or a delay | The later work still belongs to the order's trace | Tester | auto |
| P6-03 | Requests that fail: 403, 404, 503, and a refused card | Visible as such in the trace | Tester | auto |
| P6-04 | Look for tokens, passwords, card data, mail addresses, home addresses in traces, metrics and logs | None | Tester | auto |
| P6-05 | A client sends its own, broken or very long trace header | No 500; the order is not affected | Tester | auto |
| P6-06 | Metrics of every service, both copies of tracking-service and the gateway | All are collected; a stopped service is shown as down | Plan | auto |
| P6-07 | Place, cancel and deliver a known number of orders | The numbers in the metrics rise by exactly as many | Tester | auto |
| P6-08 | Call many different orders, dishes and unknown paths | The number of metric series stays small: no IDs in labels | Tester | auto |
| P6-09 | Metrics, health and admin pages called from outside, without a login | Not reachable through the gateway | Tester | auto |
| P6-10 | **The trace and metric servers are down, slow, or silent** during orders | No order fails or takes longer; memory does not grow without end | Tester | auto |
| P6-11 | An order waits longer than its step should take: payment, restaurant, delivery each down | It appears in the list of stuck orders, with the step, since when, and why | Plan | auto |
| P6-12 | A healthy order; one that waits for a restaurant or driver within its deadline; a finished one | Not in the list | Tester | auto |
| P6-13 | The stopped service returns | The order goes on, and leaves the list by itself | Plan | auto |
| P6-14 | A message lands in the dead-letter topic | The admin sees it, with the reason | Plan | auto |
| P6-15 | The list as customer, restaurant, driver, nobody | 403 or 401 | Plan | auto |
| P6-16 | Many stuck orders at once; order-service restarts | The list stays quick, complete, and the same after the restart | Tester | auto |
| P6-17 | The admin resends the current step: twice, at the same moment, after the first command was obeyed, on an order that moves by itself, on a finished one, for each kind of step | Done once: one charge, one driver, one ticket; or a clear refusal. The money and driver checks hold | Tester | auto |
| P6-26 | Bring about each reason the list can give | The reason is the true one, and the customer's money (held, charged, none) is right | Tester | auto |
| P6-27 | Start without the trace and metric servers at all | Everything works as before | Plan | auto |
| P6-28 | Resend, called by others than an admin | 403 or 401, and nothing is sent | Tester | auto |
| P6-18 | Run the documented load test from an empty machine | It runs as described and prints its result | Plan | check |
| P6-19 | **Raise the load step by step** and measure independently | The part that slows down first is the one the implementer names, and the cause can be shown | Plan | check |
| P6-20 | Relieve the named part, and load again | The limit moves; if not, the named cause is wrong | Tester | check |
| P6-21 | More load than the platform can take, then none | Quick refusals rather than endless waiting; it recovers alone; nothing is lost | Tester | check |
| P6-22 | After every load run | The money and driver checks hold for every order; every outbox is empty | Tester | auto |
| P6-23 | Compare an order's time without and with tracing | No clear difference | Tester | check |
| P6-24 | Postgres, Kafka and Redis restart together several times | Every service answers again | Tester | check |
| P6-25 | All tests of phase 0 to 5 again | Same results | Plan | auto |
| P6-29 | Start the new version on a phase 5 database, with orders in six different steps and messages still waiting | Every order finishes, with the right money | Tester | check |
| W6-01 | In the browser: the admin opens the list, on a computer and a phone | Stuck orders with step, age and reason; empty when all is well | Plan | auto |
| W6-02 | In the browser: another role opens the admin page by its address | No data is shown | Tester | auto |

## Phase 7: Kubernetes

Done when: *you update one service while orders keep flowing.*

Written before the handover, from one line of the plan: "Run it all on a local cluster".
Names, ports and the kind of cluster follow the implementer's contract.

| ID | Case | Expected | Source | How |
|---|---|---|---|---|
| P7-01 | Follow the written steps on a machine without a cluster | Everything becomes ready without steps that are not written down | Plan | check |
| P7-02 | Log in, order, accept, deliver, follow the driver live, review, through the cluster's address | Works as with Docker Compose, in the browser too | Plan | auto |
| P7-03 | **Update each service, one after another, while orders arrive every second** | No request fails and no order is lost; the money and driver checks hold | Plan | auto |
| P7-04 | Update order-service while orders are in every step of the saga | Every order goes on from its step | Plan | auto |
| P7-05 | Update tracking-service while customers watch the map | The page connects again by itself; positions go on | Tester | auto |
| P7-06 | Update the gateway during requests and open connections | Running requests finish; no 502 or 503 | Tester | auto |
| P7-07 | Is the new version really running after an update? | Every pod has the new image; no old one remains | Tester | auto |
| P7-08 | **Update to a version that cannot start**, during orders | The old version goes on serving; the update can be taken back | Tester | auto |
| P7-09 | Update with a change of the database | The old and the new version work side by side for that time | Tester | check |
| P7-10 | Two copies of each service that may have two | Outbox, deadlines, offers and mails happen once, not twice | Tester | auto |
| P7-11 | Kill a pod of each service in the middle of orders, without warning | Kubernetes replaces it; every order finishes | Plan | auto |
| P7-12 | Restart the pods of Postgres, Kafka, Redis and Keycloak | Data and users are still there; every service answers again | Tester | auto |
| P7-13 | Stop and start the whole cluster | Orders, menus and payments are still there | Tester | check |
| P7-14 | A service is alive but its database is away | Not restarted again and again; it answers when the database is back | Tester | auto |
| P7-15 | Look for passwords and keys in the files of the repository and in plain settings | Only in Secrets; only demo values in the repository | Tester | check |
| P7-16 | Reach databases, Kafka, inner pages and `/internal` from outside the cluster | Not possible | Tester | auto |
| P7-17 | Limits: memory of each pod, under the load of phase 6 | No pod is killed for memory | Tester | check |
| P7-18 | The failure tests of the plan, on the cluster | Same results as with Docker Compose | Plan | auto |
| P7-19 | Docker Compose still works, with all tests of phase 0 to 6 | Same results | Plan | auto |
| P7-20 | Remove everything as described | Nothing of the platform remains | Tester | check |

Tools: `k8s/keep-ordering.cjs <seconds> [orders per second]` places orders without a break while someone changes the
cluster. It counts every request that fails, and then checks that each order was delivered, charged once, and got its
three mails. It needs the simulated drivers: 100 of them can deliver 2 to 3 orders a second. Do not change the number of
drivers during a run: a driver who disappears keeps the order.

For P7-19 on the cluster address, leave out W5-03 and W6-01, which stop Compose services.

## Later phases

None. Phase 7 is the last one in the plan.

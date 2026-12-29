# Test cases: phase 0 and phase 1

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

## Later phases

The ten rows of the plan's "Failure tests" table become automated tests with phase 2
(restaurant, Stripe, duplicate message, crash) and phase 3 (drivers).

# 5. Payment: write down the question, then ask

**Chose:** a command from the saga only writes "ask for a hold" into the database. `PaymentWorker` then asks the card provider, with no
transaction open, and writes down the answer. If there is no clear answer, it asks the same question again with the same idempotency
key, and waits longer each time. The provider treats the same key as the same request, so money moves once.

This covers the hard case: the provider charges the card and the answer gets lost, or payment-service dies before it reads it.

**Rejected:**
- *Calling the provider while reading from Kafka.* One slow answer would hold up every order behind it.
- *Treating a timeout as a failure.* The customer could be charged for a cancelled order.

**Ordering and paying are two calls.** The order exists first and waits 15 minutes for a payment, so a declined card does not mean
ordering again.

**Without a Stripe key,** a simulated provider with its own records is used, so the project runs without an account. Live Stripe keys
are refused at the start.

**Costs:** a card whose bank wants an extra check (3-D Secure) is declined, because our page cannot show that check yet.

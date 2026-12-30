# 9. Mails, search and reviews: nobody waits for them

**Chose:** three services that only listen. They learn everything from Kafka, keep their own copy, and no other service ever asks them
anything. So stopping any of them cannot stop an order. What they missed waits in Kafka for up to 7 days.

**The message carries what the reader needs.** `order.events` now has the restaurant, total and driver, although order-service could be asked
for them. An hour later it may be down, or the answer may be different.

**Mails.** Reading events and sending mails are two jobs with a table between them. The event becomes a row, and workers send the rows. A mail
server that hangs blocks four workers and never Kafka. A refused address only holds up the later mails about the same order.
A crash between "the mail server took it" and "saved as sent" sends one mail twice. SMTP has no way to avoid that, so the rule is: rather
twice than never.

**Mail addresses stay in Keycloak.** notification-service looks one up when it sends. The other way, an address in every order event, would put
personal data in Kafka and in several databases. The price: its account may read all users of the realm, and nothing else.

**Search is a copy.** `MenuChanged` carries the whole menu and a version. A reader needs only the newest one, so missed, repeated and late
messages do no harm. restaurant-service announces all menus when it starts, so an empty search database is filled by restarting it.
The version goes up under a lock on the restaurant. Otherwise two changes at once could each announce a menu without the other.

**200 dishes at most.** Kafka refuses messages above 1 MB. One that is too big would sit at the head of the outbox and block every message behind
it, kitchen tickets included. The limit keeps the largest menu below that.

**Reviews.** `OrderDelivered` creates an empty review, and only its customer can fill it in. That makes "only after delivery" and "only once"
a matter of one row. The average comes from a sum and a count that are changed in place, so reviews at the same moment all count.

**Rejected:**
- *Elasticsearch.* Better at ranking and languages, but it needs more memory than all three services. PostgreSQL's trigram index finds
  beginnings of words and small typing mistakes.
- *Search inside restaurant-service.* Less to run, but a flood of searches would then slow down the kitchen board.
- *Asking order-service "was this delivered?" on every review.* Reviews would stop when it does.

**Costs and limits:**
- Ten Java processes now. Together the containers used about 4 GB in a quiet system.
- Search without a hit looks at every dish once more for typing mistakes. Fine for thousands of dishes, not for millions.
- Accents are ignored completely, so "phở" also finds "phố".
- Nobody checks reviews for insults, and restaurants cannot answer.
- Orders delivered before this phase cannot be reviewed.

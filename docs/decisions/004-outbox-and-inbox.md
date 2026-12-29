# 4. Outbox and inbox

**The problem:** a service must change its database and send a message. If it crashes between the two, either the message is lost or
it speaks of a change that never happened.

**Chose:**
- *Outbox:* the message is saved in the same transaction as the change. A poller sends it and then deletes it. A crash in between
  sends it twice, never zero times.
- *Inbox:* the ID of each message is saved in the same transaction as the work it caused. The second copy finds its ID and stops.
- One message is sent at a time, in the order they were saved, by one copy of the service at a time. This keeps the messages of an
  order in sequence even when a send fails.

**Rejected:**
- *Kafka transactions.* They cover Kafka, not PostgreSQL.
- *Reading the database log with Debezium.* Faster, but one more system to run on a laptop.
- *One shared library for this code.* The plan allows only message classes to be shared, so each service has its own copy of three
  small classes. A change must be made three times.

**Costs:** up to 0.1 seconds of waiting per message, and sending one at a time limits the speed. Phase 6 will measure it.

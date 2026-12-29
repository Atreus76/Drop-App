# 7. No virtual threads

**Chose:** all services run on normal threads.

**Why:** a virtual thread runs on one of a few carrier threads, one per processor core. On Java 21, a virtual thread that waits inside
a `synchronized` block keeps its carrier. The Kafka client writes log lines inside such blocks, and the log has a lock of its own.
After a restart of Kafka, all listeners log at once. If four of them wait for that lock on four cores, the thread whose turn it is
has no carrier left to run on. Nothing moves again, web requests included.

The tester saw this happen once in order-service, and a thread dump showed the cause. It is a race, so a test that passes does not
prove that it is gone. That is why the cause is removed instead of made less likely.

**The gateway** has no Kafka client and kept its virtual threads at first. Since phase 4 it forwards WebSockets, and that library sends
while it holds such a block. Four customers with a dead connection could stop everyone else, so it uses normal threads too.

**The health check missed it.** Docker needed 30 failed checks in a row, about four minutes. Now it is three, about 20 seconds, with
150 seconds of patience at the start. Compose shows an unhealthy container but does not restart it. Kubernetes can do that.

**Rejected:**
- *Only the listeners on normal threads.* It needs more code, and any other library with the same habit could bring the problem back.
- *Fewer listener threads.* It makes the race rarer and does not remove it.
- *Java 24 or newer, where waiting in `synchronized` no longer keeps the carrier.* The plan says Java 21. After an upgrade to the next
  long-term version, virtual threads can come back.

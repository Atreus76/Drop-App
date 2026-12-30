# 11. Kubernetes: update one service while orders keep flowing

**Chose:** the whole system on one computer with [kind](https://kind.sigs.k8s.io), which runs Kubernetes inside Docker. Plain manifests in
`k8s`, put together by Kustomize, which is part of `kubectl`. Docker Compose stays the quick way to work on the code.

**How an update stays invisible.** A new copy starts beside the old one and gets requests only when it says that it is ready. Then the old copy
is taken off the list, but works on for 5 seconds, because the news needs a moment to reach everyone. Only then is it told to stop. It
finishes its requests and leaves Kafka, so its messages go to the others at once. The order matters: without the 5 seconds, a few
requests would reach a copy that has just closed.

**The rest was there already.** Inbox and outbox (decision 4) make it safe that two copies run side by side, or that one dies in the middle
of a message. The services wait on readiness, not on each other, so they may start in any order.

**"Ready" and "alive" are two questions.** A copy that is not alive is restarted, and "alive" does not look at databases. If it did, a
short outage of PostgreSQL would restart every service, and make it longer.

**The image's own ID is its tag.** Kubernetes updates a service when its tag changes. Unchanged code gives the same jar and so the same image,
and that is why `k8s/deploy.sh` can always deploy everything and still touch only what changed. A tag like `latest` would never update.

**One service after the other,** also when all have changed, for example after a new Java version. All nine at once on 4 processors made
3 of 7,940 requests fail.

**Copies.** Two of the gateway, order-, restaurant- and tracking-service: when one is killed, the other answers. The others have one, to save
memory. An update does not need two, because the new one starts first. Without restaurant-service nobody can start an order; when its
only copy was killed, it was away for 14 seconds. That is why it has two.

**Changing a table.** The new version changes the database while the old one still runs. So a change must suit both: add a column first, and
remove the old one in a later update. Taking an update back does not take back its database change.

**What was measured** (4 processors, one new order per second, 100 simulated drivers):

| What happened | Requests | Failed | Orders |
|---|---|---|---|
| order-service changed and deployed | 3,934 | 0 | all delivered |
| Every other service replaced in turn, the gateway twice | 7,272 | 0 | all delivered |
| Seven services killed without warning, then an order-service that cannot start | 6,918 | 59 | all delivered |

The 59 were the 14 seconds of restaurant-service, when it had one copy. With two, the same kill made none of 717 requests fail. Each delivered order had one hold and one charge.

**Found on the way.** tracking-service stopped when Redis needed more than a second to answer during the start. It now tries again. And without its database,
a service told some visitors of public pages to log in; now it says "try again in a moment".

**Rejected:**
- *Helm.* Good for giving software to others with many settings. Here there is one setup, and templates would hide it.
- *A service mesh, an ingress controller.* The gateway already is the one entrance.
- *Operators for PostgreSQL and Kafka.* Right for a real cluster, too much for one computer.
- *Scaling by load.* It needs a metrics server, and more than one machine to be worth it.

**Costs and limits:**
- One machine, and one copy of PostgreSQL, Kafka, Redis and Keycloak. When one of those restarts, the system waits for it.
- The passwords in `k8s/kustomization.yaml` are demo values. A real cluster needs real ones, from outside the repository, and TLS.
- The dashboard and traces of phase 6 run only with Docker Compose.
- `deploy.sh` stops at a version that cannot start after up to 6 minutes. The old one serves all that time.

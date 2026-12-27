# Stateless services in production (Node.js)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-scalability-stateless-services.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

A shopping-cart service starts life on one server, and everything it knows
lives in its own memory: the logged-in sessions, the carts, the rate-limit
counters, the uploaded avatars on its disk, a reminder cron job, the
websocket connections it pushes cart updates to, a price cache and the
config it read at boot. Then traffic grows, the team puts four copies
behind a round-robin load balancer, and the service starts to misbehave:
people are logged out on their next click, items vanish from carts, the
rate limit lets four times as much through, an uploaded avatar is a 404 on
three servers out of four, the reminder email goes out four times, and
every deploy or scale-in throws away whatever the removed servers held. A
**stateless service** keeps nothing in the process that another request
needs: any instance can serve any request, so instances can be added,
removed, restarted and replaced at will. This lesson takes the stateful
shop and moves each piece of state out of the process, one step at a
time, measures what each step fixes and what it costs (an extra network
hop, a store that can fail, a hot key, a bigger cookie), and then runs the
fleet through scaling 2 to 8 to 3 instances, rolling deploys and a store
outage.

There is no basic version of this lesson elsewhere in the repo; readiness
and liveness endpoints on their own are in
[designpatterns/nodejs/microservices/healthcheck](../../../designpatterns/nodejs/microservices/healthcheck/).
This lesson covers:

* the **stateful bugs** behind a round-robin balancer with 4 instances,
  each reproduced and measured: logged out on the next request, cart
  items vanishing, a rate limit multiplied by the instance count, uploads
  404 on other nodes, cron running once per instance, notifications
  reaching only the sockets on one instance, stale price caches, config
  drift, and everything lost on deploy or scale-in;
* **sessions**: an external **session store** (a simulated Redis with
  latency, TTLs and replicas) against **signed tokens** (JWT-style HMAC
  with a key id, key rotation, the revocation problem and a deny list,
  either looked up in the store or pushed by pub/sub);
* a **shared rate limiter** (sliding window, updated atomically in the
  store), **object storage** for uploads, a **leader-elected** cron with a
  lease and a **fencing token** (or a claim per tick), **pub/sub fan-out**
  for websockets and cache invalidation, and **externalised config**;
* the cost: the extra hop (p50, p95, p99), token size on every request,
  the store as a single point of failure and its **hot keys**, **sharding
  by session id** on a hash ring and what rebalancing does to sessions;
* **consistency**: read-your-writes for the cart when reads go to a
  lagging replica, the anomaly and the fix (the client carries the
  version it wrote), and what an async failover loses;
* **graceful shutdown** with connection draining (SIGTERM, readiness false
  first, keep serving through a pre-stop wait, stop accepting, finish
  in-flight requests), zero lost requests in a rolling deploy against a
  hard kill;
* a failure table, JSON logs with a request id and the instance that
  answered, `GET /metrics`, a deterministic **virtual-clock load test**
  (traffic while the fleet goes 2 to 8 to 3, stateful against stateless),
  a short real HTTP run, and a capacity plan at 1x, 10x and 100x.

Everything is Node.js 22 with **zero dependencies** (`node:http`,
`node:crypto`, `node:test`). The folder is self-contained: nothing in it
depends on the folder depth. Related lessons: the other answer to the
logged-out bug is [sticky-sessions](../sticky-sessions/); adding and
removing instances by load is [auto-scaling](../auto-scaling/); the
balancer and its health checks are [load-balancing](../../load-balancing/);
the shared cache and its hot keys are
[distributed-cache](../../distributed-cache/); rate-limit algorithms in
depth are [rate-limiting](../../rate-limiting/). Hash rings are in
[consistent-hashing](../../consistent-hashing/) and leases with fencing in
[leader-election](../../leader-election/).

## When to use it, and when not to

Make a service stateless when:

* it runs as **more than one instance** behind a balancer, or will;
* instances come and go: **autoscaling**, spot or preemptible machines,
  rolling deploys several times a day, a scheduler that moves containers;
* you want any instance to be **disposable**: a crash or a restart should
  cost the in-flight requests at most, never a user's session or cart;
* the balancer should stay simple (round robin or least connections, no
  affinity), so load spreads evenly and a hot user cannot pin a server.

Keep some state in the process, or do not bother, when:

* it is **one instance** and will stay one (an internal tool, a batch job);
  a restart that logs everyone out may be acceptable;
* the state is a **cache** that can be rebuilt from elsewhere: keep it
  local, give it a TTL or invalidation, and treat a miss as normal (this
  lesson keeps the price cache local, with invalidation);
* the work is **inherently stateful and long-lived**: a game server, a
  video call, a websocket hub, a stream processor with local state stores.
  There you route by key on purpose (sticky sessions or partitioning) and
  plan for handing the state over, as in
  [sticky-sessions](../sticky-sessions/);
* the extra hop would break a **latency budget** measured in microseconds
  (in-process matching engines, for example): there the state stays local
  and the design is about replication, not statelessness.

### Requirements

Functional:

* log in, who am I, log out; add to cart, read the cart, check out;
  product prices (an admin can change one); upload and read a file;
* a reminder job that runs once per minute across the whole fleet;
* cart updates pushed to every open connection of the user, wherever it
  is connected (in the worked examples and the tests: the HTTP service has
  no websocket endpoint);
* a rate limit of 20 requests per 10 s per client IP, across the fleet;
* config (rate limit, version) changed without a redeploy;
* scale out, scale in and deploy without errors or lost sessions.

Non-functional (what the code and the tests hold it to):

* **zero** logged-out users, lost cart items, stale cart reads or broken
  checkouts while the fleet scales 2 to 8 to 3 instances
  (`stateless, session store` row of the load test);
* **zero** refused or cut requests in a rolling deploy of 8 instances
  under 50 shoppers/s (graceful drain row);
* store cost: at most 3 store round trips per request on average (2.98
  measured), adding about 1 ms to the p50 (3.48 ms against 2.33 ms);
* a store outage of 10 s degrades the service (pages that need the store
  fail) but the **rate limiter fails open** and nothing is lost when the
  store comes back; with a replica promoted after 2 s, errors stay under
  2% (1.8% measured) but the last writes can be gone (async replication);
* token sessions add at most 300 bytes per request (194 measured for a
  15-character user name) with no cart in the token, and revocation takes
  effect within the pub/sub delay, also on instances that start later;
* a cron tick runs at most once, also when the old leader wakes up from a
  pause (fencing, and a sink that knows the tick). A leader that is stopped
  gracefully hands its lease over; after a crash one tick can be missed.

## Architecture

![Architecture: browsers, phone apps and a bot call a round-robin balancer that health-checks GET /ready every 2 s; behind it identical shop instances keep only code, env and invalidated caches, and drain on SIGTERM; the shared state lives outside: a sharded session store with replicas (sessions, carts, rate-limit windows), object storage, pub/sub, a lease with fencing for the cron leader and the config key; signed tokens are the alternative to the session store. The bottom panel lists each piece of state, where it went and the measured fix, for example logged out 6/8 to 0/8 and bot let through 80/100 to 20/100](docs/architecture.png)

The balancer in the picture is the one of the simulation. The service that
`make run` starts has a simpler one inside the process: it looks at its
instances every 100 ms, drops one at the first look that finds it not
ready, and waits 300 ms before it stops a leaving instance.

The same `ShopInstance` code runs stateful or stateless: every piece of
state has a switch, so each step of the lesson is one option change.

```mermaid
flowchart LR
  C1[Browser: session cookie, cv cookie] --> LB
  C2[Phone app: Bearer token, X-Cart-Version] --> LB
  C3[Bot: 20 req/s, one IP] --> LB
  LB[Round-robin balancer<br/>GET /ready every 2 s<br/>out after 2 failures] --> I1[i-1]
  LB --> I2[i-2]
  LB --> IN[i-N]
  subgraph Instances [Identical instances: code, env, invalidated caches]
    I1
    I2
    IN
  end
  Instances --> S[(Session store<br/>sess, cart, rl windows, denied tokens<br/>4 shards on a hash ring<br/>primary + async replica)]
  Instances --> O[(Object storage<br/>uploads)]
  Instances <--> P{{Pub/sub<br/>cart events, price<br/>invalidation, deny list}}
  Instances --> L[(Lease + fencing token<br/>cron leader)]
  Instances --> K[(config:shop)]
```

| state | stateful (in the process) | stateless (outside the process) | option |
|---|---|---|---|
| sessions | a `Map` of session ids | `sess:{id}` in the store, or a signed token | `sessions: memory / store / token` |
| cart | a `Map` per user | `cart:{user}` in the store, atomic update, versioned | `cart: memory / store` |
| cart reads | local | `primary`, `replica` (may be stale) or `replica-ryw` | `cartReads` |
| rate limit | sliding window per process | the same window, updated atomically in the store | `rateLimit: local / shared` |
| uploads | the instance's own disk | object storage | `uploads: disk / object` |
| cron | every instance runs it | a lease with a fencing token, or a claim per tick | `jobs: every / leader / once` |
| websocket fan-out | only this process's sockets | publish; each instance delivers to its own sockets | `fanout: local / pubsub` |
| price cache | local, never told | local, invalidated by pub/sub | `cache: local / invalidate` |
| config | read once at start | `config:shop` in the store, cached 5 s | `config: baked / external` |
| logout of a token | impossible | deny list in the store: looked up, or pushed by pub/sub and read once at start | `denyList: none / store / pushed` |

Code map:

| file | what it holds |
|---|---|
| `src/app.js` | `ShopInstance`: the routes, every state option, the sliding window, the two halves of a checkout, the deny list, the lease and the sink |
| `src/store.js` | the simulated Redis: shards, hash ring, replicas with lag, TTLs, atomic update, pub/sub, outages, failover, hot keys; object storage |
| `src/tokens.js` | HS256 tokens with a key id, keyring rotation, clock skew, `alg: none` rejection, token size |
| `src/hash.js` | FNV-1a hash, hash ring with virtual nodes, modulo router, key movement |
| `src/cluster.js` | a fleet on the virtual clock: round-robin balancer, health checks, CPU queue, scale, hard kill, close-first and graceful shutdown, rolling deploy |
| `src/simulation.js` | the load test on the virtual clock (scaling, deploys, store outage) |
| `src/http.js`, `src/index.js` | the real HTTP service: in-process fleet behind a balancer, admin routes, SIGTERM drain |
| `src/observability.js`, `src/metrics.js`, `src/log.js` | Prometheus metrics, JSON logs |
| `src/capacity.js` | the capacity plan |
| `scripts/scenarios.js` | the six worked examples |

## How it works

![How it works: 1. a grid of the nine steps from stateful to stateless against eight bugs, red where a bug shows and green where it is fixed; 2. session store against signed tokens: added latency of GET /cart, cookie bytes, key rotation and revocation; 3. read-your-writes on a lagging replica: 40.2% stale without it, 0% with it; failover loses 198 writes; 4. one instance leaves a fleet of 4: hard kill and close-first refuse 330 requests, a 1 s pre-stop 230, a 5 s pre-stop none](docs/algorithms.png)

### Sessions: a store or a signed token

With `sessions: store`, login writes `sess:{id}` (22 random characters,
128 bits) with a 15 minute TTL, and every request reads it: one store hop.
Any instance finds it, and a logout deletes it everywhere at once.

With `sessions: token`, login signs the claims instead:

```
base64url({"alg":"HS256","typ":"JWT","kid":"k1"}) . base64url({"sub":"ann","jti":"...","iat":...,"exp":...}) . base64url(HMAC-SHA256)
```

Any instance checks the signature with the keyring (`timingSafeEqual`)
and needs no hop. The verifier insists on `HS256` (an `alg: none` token is
rejected, a classic JWT bug), looks the key up by `kid`, and accepts
`exp` up to 30 s of clock skew. Three costs come with it:

* **revocation**: a token is valid until it expires, so logout cannot
  take it back. A deny list fixes that: the token id goes into the store
  (one hop per request again, but only for a small set) or is pushed to
  every instance by pub/sub (no hop, but a short window until the message
  arrives). Pub/sub only reaches instances that are running, so a logout
  also writes the pushed list to one key of the store (`deny:list`), and an
  instance that starts subscribes first and then reads it once. Without
  that, every logged-out token works again on the next instance that a
  scale-out or a deploy starts. The deny entry must live until `exp + skew`,
  not `exp`, or the token works again for the last 30 s (a bug this lesson
  had; see `bug_deny_list_entry_expires_before_token_with_clock_skew`);
* **key rotation**: sign with the new key, keep verifying the old one
  until every token it signed has expired (one token lifetime). Retiring
  it earlier logs those users out;
* **size**: the token travels on every request. 224 bytes against a 30
  byte session cookie with only the user, the token id and the two times in
  it (every role or tier claim makes it longer); putting the cart in the token
  grows it to 2.5 KB at 40 items, and cookies stop at about 4 KB.

### The cart, versions and read-your-writes

The cart is `cart:{user}`, changed with an atomic update in the store (the
equivalent of a Lua script or a transaction), and every write, a checkout
too, returns the shard's log position as the **cart version**. Reads can go
to a replica to take load off the primary, but replicas trail by a little
(0.5 ms + exp(1 ms) in the model, with a 1% tail of 20 to 100 ms). A user
who adds an item and the page that refreshes the cart badge 2 ms later, on
another instance, can see the cart without the item. The fix is to let the
client carry what it wrote: the response sets `X-Cart-Version` and a `cv`
cookie, the next read sends it back, and an instance reads the replica only
if the replica has reached that version, otherwise the primary. Users who
have not written recently never pay for it.

The version is a position in the log of one shard. When a resize moves the
cart, its new shard continues above every position handed out before, and
its replica is not read until it holds the whole copy, so the version the
client still has keeps its meaning.

### Checkout: a cart leaves only when it is paid

The payment call takes a while (50 ms by default in the service, 80 ms in
the load test), and an instance can die in the middle of it. So a checkout
has two halves, each one atomic store operation on the cart's key:

1. turn the items into an **order** with an id, still stored with the cart;
2. after the payment, take the order away.

If the instance is killed in between, the client gets a 502, `GET /cart`
still shows the items, and the next checkout finds the unpaid order and
finishes it under the **same id**. A real payment call takes that id as its
idempotency key, so the retry cannot charge twice. An item that is added
meanwhile stays in the cart for the next order. Deleting the cart first,
which this lesson did at the beginning, loses it in every crash during a
payment (`bug_checkout_cut_during_payment_loses_the_cart`). One case is
left: if only the answer gets lost, after the second half, the order is
complete and a retry gets 409, cart is empty.

### The shared rate limiter

A sliding window counter (this window's count plus the previous window's
count weighted by how much of it still overlaps) per client IP, kept in
`rl:{ip}` and updated with one atomic store operation. In the process,
each instance has its own window, so the fleet lets through 20 per 10 s
per instance: the limit grows with the fleet. When the store is down the
shared limiter **fails open** (lets requests through and counts
`rate_limit_fail_open_total`), so an outage of the limiter does not
become an outage of the shop.

### Uploads, cron, fan-out, cache and config

* uploads go to **object storage** (slower, 15 ms + exp(10 ms) in the
  model, but readable from every instance), never the local disk;
* the reminder job needs one runner: a **lease** elects a leader and hands
  out a **fencing token** that increases with every new lease. Holder,
  token and end of the lease are one value under one key, changed in one
  atomic step, so an error in between cannot leave a leader without a
  token. The sink that sends reminders refuses a token lower than one it
  has seen, so a leader that paused past its lease (a long GC pause, a
  frozen VM) cannot run the job after the new leader has. If the old one
  wakes up *before* the new one reaches the sink, its token is still the
  highest seen: that is why the sink also refuses a tick it already has.
  The lease lasts 90 s and ticks come every 60 s, so after a crash of the
  leader one tick can be missed; a graceful stop hands the lease back.
  `jobs: once` instead claims each tick (`setNX job:reminders:{tick}`);
* websocket connections stay where they are, but cart events are
  **published**, and every instance delivers them to its own sockets. The
  sockets exist only in the worked examples and the tests
  (`ShopInstance.connect`). An event is published after its write: if only
  the channel's shard is down, the write still answers 200 and the event
  is lost and counted (`pubsub_publish_failed_total`);
* the price cache stays local, and a price change **publishes an
  invalidation**;
* config lives in `config:shop`, read through a 5 s local cache (reading
  it on every request makes it the hottest key in the store, see example
  4).

### Graceful shutdown

On SIGTERM an instance: (1) answers `GET /ready` with 503 but keeps
serving, so the balancer takes it out at its next checks; (2) after the
pre-stop wait, closes its listener; (3) finishes in-flight requests (at
most the drain timeout), then exits. Two mistakes are easy: exiting at
once (in-flight requests are cut, and the balancer keeps sending new
ones until its checks notice), and closing the listener before readiness
goes false (nothing is cut, but new requests hit a closed port). The
pre-stop wait has to cover the balancer's detection window: in the
simulation 2 failed checks 2 s apart, 3.3 s after the signal, so its
pre-stop is 5 s. The process itself waits `PRESTOP_MS`, 2 s by default,
which is short to make the demo quick: set it above the window of your own
balancer.

## Worked examples

`make run-all` runs all six examples (`scripts/run-scenarios.js`) and then
the smoke check. Every number below comes from
`tests/regression/golden/*.json`, which `make test` checks.

### 1. From stateful to stateless, one step at a time (`steps.json`)

Four instances behind a round-robin balancer, rate limit 20 per 10 s per
IP. Each row keeps the changes above it. The columns are the bugs: a
user's 8 requests after login (logged out), 8 items added then checkout
(items checked out; the client logs in again on a 401, like a browser),
100 requests from one IP, an upload read 4 times, 10 cron ticks, a user
with a socket on every instance who adds 4 items (16 deliveries
expected), a price change read 4 times, a config change seen by 4
instances, and a redeploy of every instance.

```
step                                       logged out/8  checkout items/8  bot let through/100  upload reads failed/4  cron runs/10 ticks  notifications/16  stale price/4  old config/4  session after deploy  cart after deploy/2
0. everything in the process (stateful)               6                 0                   80                      4                  40                 0              3             4                    no                   0
1. sessions in the session store                      0                 2                   80                      3                  40                 4              3             4                   yes                   0
2. + cart in the store                                0                 8                   80                      3                  40                 4              3             4                   yes                   2
3. + shared rate limiter                              0                 8                   20                      3                  40                 4              3             4                   yes                   2
4. + uploads in object storage                        0                 8                   20                      0                  40                 4              3             4                   yes                   2
5. + leader-elected cron (lease)                      0                 8                   20                      0                  10                 4              3             4                   yes                   2
6. + pub/sub fan-out                                  0                 8                   20                      0                  10                16              3             4                   yes                   2
7. + cache invalidation by pub/sub                    0                 8                   20                      0                  10                16              0             4                   yes                   2
8. + external config                                  0                 8                   20                      0                  10                16              0             0                   yes                   2
8b. sessions as signed tokens instead                 0                 8                   20                      0                  10                16              0             0                   yes                   2
zombie leader (paused past its lease): without fencing tick 2 ran 2 times; with fencing 1 (1 stale run refused, tokens 1 < 2)
claim per tick (setNX job:reminders:{tick}): 10 runs for 10 ticks
```

How to read it: in step 0, 6 of 8 requests land on an instance that never
saw the session (only 2 of 8 go back to the one that issued it); the
checkout finds no items because the client logged in again 9 times and
each instance kept its own cart; the rate limit lets 80 through (20 on
each of 4); the upload reads fail with 401 because the session is lost.
Step 1 fixes logins but the cart still lives in four places (2 of 8
items). Every step removes exactly the bug it is about, and the uploads
column shows why order matters: in step 1 the reads stop failing with
401 and start failing with 404.

### 2. Session store against signed tokens (`sessions.json`)

```
GET /whoami, in-process memory (sticky)                   0 hops, added p50 0 ms, p95 0 ms, p99 0 ms
GET /whoami, session store                                1 hops, added p50 0.36 ms, p95 0.73 ms, p99 3.04 ms
GET /whoami, signed token, no deny list                   0 hops, added p50 0 ms, p95 0 ms, p99 0 ms
GET /whoami, signed token + deny list in the store        1 hops, added p50 0.36 ms, p95 0.73 ms, p99 3.04 ms
GET /whoami, signed token + deny list pushed by pub/sub   0 hops, added p50 0 ms, p95 0 ms, p99 0 ms
GET /cart,   in-process memory (sticky)                   0 hops, added p50 0 ms, p95 0 ms, p99 0 ms
GET /cart,   session store                                2 hops, added p50 0.76 ms, p95 1.29 ms, p99 7.97 ms
GET /cart,   signed token, no deny list                   1 hops, added p50 0.36 ms, p95 0.73 ms, p99 3.04 ms
cookie with  0 cart items in the token: 224 bytes (session id cookie 30); overhead 194 bytes per request
cookie with 10 cart items in the token: 796 bytes (session id cookie 30); overhead 766 bytes per request
cookie with 40 cart items in the token: 2,476 bytes (session id cookie 30); overhead 2,446 bytes per request
token overhead at 10,000 req/s: 1.94 MB/s; cookie limit 4,096 bytes
key rotation at 10 min, old key retired at 15 min: 59 of 241 users logged out early; retired at 25 min (one lifetime later): 0
logout, deny list none  : replayed token accepted 4/4 right after (before pub/sub delivers), 30/32 over the next 16 min
logout, deny list store : replayed token accepted 0/4 right after (before pub/sub delivers), 0/32 over the next 16 min
logout, deny list pushed: replayed token accepted 3/4 right after (before pub/sub delivers), 0/32 over the next 16 min
```

The store hop model is 0.25 ms + exp(0.15 ms) with 1% of hops taking 2 to
12 ms (a GC pause, a slow shard, a retransmit), so the p99 is where the
hop shows. A token saves the session hop but not the cart hop. With no
deny list a stolen or logged-out token stays good for 15 minutes; the
store deny list closes that at once; the pushed one after the pub/sub
delay (50 ms here: 3 of 4 replays right after logout landed on instances
that had not heard yet).

### 3. Read-your-writes on a lagging replica (`consistency.json`)

```
login, add an item, refresh the cart 2 ms later through the round-robin balancer (another instance); 1,000 users per row
replica lag 0     ms, reads from replica    :     0% stale,     0% of reads on the primary
replica lag 5     ms, reads from replica    :   100% stale,     0% of reads on the primary
replica lag 5     ms, reads from replica-ryw:     0% stale,   100% of reads on the primary
replica lag 100   ms, reads from replica    :   100% stale,     0% of reads on the primary
replica lag 100   ms, reads from replica-ryw:     0% stale,   100% of reads on the primary
replica lag model ms, reads from replica    :  40.2% stale,     0% of reads on the primary
replica lag model ms, reads from replica-ryw:     0% stale,  40.2% of reads on the primary
replica lag model ms, reads from primary    :     0% stale,   100% of reads on the primary
failover with 100 ms lag at 1,000 cart adds/s (2,000 store writes/s): 198 writes lost, 99 of 1,000 acknowledged cart items gone
```

(Rows for lag 1 and 20 ms are in the golden file and in `make run-all`.)
With the realistic lag model, 40.2% of the refreshes 2 ms after a write
miss the item. With read-your-writes none do, and only the 40.2% that
would have been stale go to the primary; the reads of users who have not
just written stay on the replica. The last line is the other side of
async replication: promote a replica that trails by 100 ms and the writes
in that window are gone, although the clients were told they succeeded.
(Each cart add writes twice, the cart and the shopper's rate-limit window,
so 100 ms hold about 200 writes and 100 cart items.)

### 4. Sharding the session store, rebalancing and hot keys (`store_scaling.json`)

```
add a 5th shard to 4: ring moves 22.8% of 100,000 session keys, hash mod N 80.1%
ring   without copy: 77% of sessions still found; keys per shard max/mean 1.12 -> 1.46
modulo without copy: 20.1% of sessions still found; keys per shard max/mean 1.01 -> 1.26
ring   with copy   : 100% of sessions still found; keys per shard max/mean 1.12 -> 1.15
config external-nocache: 12,807 store ops/s, busiest shard 2.05x the mean; top keys config:shop 4,000/s (31.2%), channel:cart-events 967/s (7.6%), rl:203.0.113.9 397/s (3.1%)
config external        : 8,807 store ops/s, busiest shard 1.16x the mean; top keys channel:cart-events 967/s (11%), rl:203.0.113.9 397/s (4.5%), rl:10.1.4.57 3/s (0%)
```

Sessions are sharded by session id. On a hash ring (128 virtual nodes per
shard) adding a fifth shard moves about a fifth of the keys (22.8%); with
`hash mod N` four fifths move. A key that moved and was not copied is a
logged-out user, so a resize copies the moving keys before the router
switches (100% found). Reading `config:shop` on every request puts 31% of
all store traffic on one key and one shard (2.05x the mean); a 5 s local
cache removes it from the top list.

### 5. One instance leaves a fleet of 4 (`shutdown.json`)

```
4 instances, 400 requests/s (20% uploads to object storage, 40 ms + exp(40 ms)), health check every 2 s, out after 2 failures; SIGTERM to one instance at 10 s
hard        pre-stop    0 ms: 330 refused, 1 cut, left the rotation after 3.3 s, exited after 0 s
close-first pre-stop    0 ms: 330 refused, 0 cut, left the rotation after 3.3 s, exited after 0.09 s
graceful    pre-stop 1000 ms: 230 refused, 0 cut, left the rotation after 3.3 s, exited after 1.11 s
graceful    pre-stop 5000 ms:   0 refused, 0 cut, left the rotation after 3.3 s, exited after 5 s
```

The balancer needs 3.3 s to take the instance out (the next check plus a
second failure). Exiting at once cuts the upload in flight and refuses
the 330 requests the balancer still sends; closing the listener first
saves the in-flight one but not the rest; a 1 s pre-stop is shorter than
the detection window; 5 s covers it and nothing is lost.

### 6. Capacity (`capacity.json`)

```
  1x: 37,037 req/s peak, 233 instances (zone-safe), 110,370 store ops/s on 3 shards (34.4 GB with replicas), tokens +7.2 MB/s, pub/sub broadcast 2,157,407 deliveries/s vs targeted 18,519, deny list 166,667 entries (10 MB), uploads 43.8 TB/year
 10x: 370,370 req/s peak, 2,316 instances (zone-safe), 1,103,704 store ops/s on 28 shards (344 GB with replicas), tokens +71.9 MB/s, pub/sub broadcast 214,444,444 deliveries/s vs targeted 185,185, deny list 1,666,667 entries (100 MB), uploads 438 TB/year
100x: 3,703,704 req/s peak, 23,150 instances (zone-safe), 11,037,037 store ops/s on 276 shards (3,440 GB with replicas), tokens +718.5 MB/s, pub/sub broadcast 21,435,185,185 deliveries/s vs targeted 1,851,852, deny list 16,666,667 entries (1000 MB), uploads 4380 TB/year
```

Explained under [Capacity planning](#6-capacity-planning).

## Real-world examples

Hedged: these describe public documentation and common practice, not how
any company runs its services today.

* **Session stores.** Express's `express-session` with a Redis store,
  Spring Session (Redis or JDBC), and Django's cache and database session
  backends all move the session out of the process, the way step 1 does.
  Redis is a common choice because a session read is one small key
  lookup.
* **Signed tokens.** JSON Web Tokens (RFC 7519) are the usual format for
  stateless sessions and API tokens. RFC 8725 (JWT best current practice)
  warns about the `alg: none` and algorithm confusion attacks this lesson
  tests for; key ids (`kid`) and published key sets (JWKS, RFC 7517) are
  how rotation is usually done.
* **Draining.** Kubernetes runs an optional `preStop` hook first, sends
  SIGTERM when the hook has finished, and sends SIGKILL when
  `terminationGracePeriodSeconds` (30 s by default, the hook included) are
  over; a readiness probe that fails takes the pod out of the Service
  endpoints. AWS load balancers have a deregistration delay (connection
  draining) for the same purpose. The ordering problem in example 5 (the
  balancer learns late) is the reason a short `preStop` sleep is common
  advice.
* **Ephemeral disks.** Platforms such as Heroku document that a dyno's
  filesystem is ephemeral and that dynos are restarted regularly, which
  is why uploads go to object storage such as Amazon S3 (which has
  offered strong read-after-write consistency since December 2020).
* **Fan-out.** Socket.IO's Redis adapter broadcasts events through Redis
  pub/sub so a message reaches sockets connected to other nodes, as step
  6 does.
* **Leases and fencing.** Martin Kleppmann's 2016 essay on distributed
  locking explains why a lock or lease needs a fencing token when the
  holder can pause; the zombie leader example reproduces that case.
* **Twelve-factor.** The Twelve-Factor App's "Processes" factor asks for
  stateless, share-nothing processes and its "Config" factor for config
  in the environment. This lesson follows those two ideas (and reads
  config from the store as well); it is a set of opinions from 2011, not
  a standard, and not every factor applies everywhere.

## Trade-offs

| choice | you gain | you pay |
|---|---|---|
| session store | instant logout, small cookie, sessions survive any instance | one hop per request (p99 3 ms in the model), the store must be up and sharded |
| signed tokens | no hop for auth, auth works during a store outage | revocation needs a deny list, key rotation discipline, about 200 bytes and up per request, claims are readable |
| deny list in the store | revocation at once | the hop comes back (but on a tiny, cacheable set) |
| deny list pushed by pub/sub | no hop | a window of the pub/sub delay; a missed message means a token that this instance does not refuse; the list must also be stored, for instances that start later |
| replica reads | load off the primary | stale reads, unless the client carries a version (read-your-writes) |
| async replication | low write latency | a failover loses the last writes (198 at 100 ms lag, 2,000 store writes/s) |
| shared rate limiter | the limit holds whatever the fleet size | a hop per request; fails open when the store is down |
| leader lease | one runner, no extra infrastructure | lease timing, needs fencing; a queue or a claim per tick is simpler for idempotent work |
| pub/sub broadcast | simple fan-out | every instance gets every event: grows with users times instances |
| graceful drain | zero errors in deploys and scale-in | slower deploys (86.4 s against 47.3 s for 8 instances) |
| sticky sessions instead | no store, no hop | uneven load (max/mean 1.18), sessions lost on scale-in and deploy |

## Back-of-the-envelope

For 20 million daily users making 40 requests a day:

* average 20,000,000 x 40 / 86,400 = **9,259 req/s**, peak at 4x =
  **37,037 req/s**;
* CPU 2.5 ms per request: one core does 400 req/s, 240 at a 60% target,
  so 37,037 / 240 = **155 single-core instances**; to survive losing one
  of 3 zones, run 155 x 3 / 2 = **233**;
* store: 37,037 x 2.98 hops = **110,370 ops/s**. A single-threaded Redis
  primary commonly handles around 100k simple operations per second;
  planning at 40,000 per shard gives **3 shards**;
* memory: sessions 20M x 10% live x 200 B = 0.4 GB; carts 20M x 30% x 7
  days x 400 B = 16.8 GB; with one replica **34.4 GB**;
* tokens instead: 194 B x 37,037 = **7.2 MB/s** of extra request bytes,
  and a deny list of 20M x 0.2 logouts / 86,400 x 4 x 900 s = **166,667
  entries** (10 MB);
* one extra hop at 0.3 to 0.5 ms in the same zone is small next to a
  page; ten sequential hops are not. Batch them (the cart read and the
  session read can be one pipeline).

## Failure modes

* **The store is down.** Everything that needs it fails: login, cart,
  checkout (store mode). Tokens keep auth working, and browse pages that
  only need the cached price keep working with either. The rate limiter
  fails open, config keeps its last value (stale-if-error). An instance
  cannot start during the outage: it reads the config and the deny list
  first. Measured: 9.33% errors over the run with a 10 s outage, 1.8% with
  a replica promoted after 2 s.
* **Failover loses writes.** Async replication acknowledged writes the
  replica never got. Bound it with a small lag, `WAIT`-style
  acknowledgement for the writes that matter (checkout: a lost order id
  means that a retry pays under a new one), or a store that replicates
  synchronously.
* **Crash during a payment.** The cart must not be gone before the payment
  has come back. Keep the order with its id until then, and retry with the
  same id.
* **Hot key.** One key on one shard gets a third of all traffic (config
  read on every request). Cache it locally with a TTL, or replicate it.
* **Resharding.** Keys that move without a copy are lost sessions (23% on
  a ring, 80% with mod N). Copy, then switch; prefer a ring or slots.
* **Balancer learns late.** An instance that exits as soon as it gets
  SIGTERM refuses requests for the detection window. Readiness false
  first, pre-stop longer than the window.
* **Zombie leader.** A paused leader runs the job after its lease
  expired. Fencing tokens and the tick itself, both checked by the thing
  that does the work.
* **Token problems.** A logged-out or stolen token works until it
  expires; a retired key logs everyone out; a deny entry that expires
  before `exp + skew` reopens the window; an instance that starts after
  the logout has to be given the list.
* **Stale reads.** A replica behind the user's own write. The client
  carries the version.

## Going deeper: running it at scale

![Scaling: 1. the virtual-clock load test with the fleet going 2 to 8 to 3 instances: logged out, items lost, stale reads, bot throughput, p99 and errors for six designs; 2. rolling deploy of 8 instances: 1,762 errors with a hard kill, 1,792 closing the listener first, 0 with a graceful drain, and 1,194 logged out for stateful sticky with a drain; 3. the store: ring 22.8% against mod N 80.1% keys moved, hot key config:shop at 2.05x the mean shard, and a 10 s store outage for store, tokens and failover; 4. the capacity plan at 1x, 10x and 100x](docs/scaling.png)

### 1. Scaling and partitioning

The instances scale horizontally with no coordination: adding one is
booting it and letting the balancer find it ready; removing one is
draining it. What scales differently is the shared state:

* the **session store** is sharded by session id (and the cart by user)
  on a hash ring with 128 virtual nodes per shard; the fullest shard stays
  within about 1.15x of the mean. Adding a shard moves about 1 / (N + 1) of
  the keys, which are copied before the router switches. In this lesson
  nothing else runs during the copy; in a live store a write that arrives
  meanwhile must go to both owners, or wait;
* **hot keys** are found with per-key counters
  (`session_store_hottest_key_share`) and handled with a local cache (the
  config key), or by spreading a key (a counter split into N sub-keys);
* **pub/sub** fan-out is broadcast here (every instance gets every cart
  event); at scale events are routed to the instances that hold the
  user's sockets (a channel per user or per shard of users);
* the **rate-limit** keys are per IP and spread with everything else;
  a single abusive IP is one hot key. Rejecting it does not relieve the
  store: a rejected request still costs one store operation (397 a second
  for the bot in example 4). Against a strong attacker let the instance
  remember "blocked until" locally, or limit at the edge.

### 2. Consistency model

* sessions and carts: **linearizable on the primary** of their shard (one
  primary per key, atomic update);
* replica reads: **eventual**, with **read-your-writes per client** when
  the client sends the version it wrote (the cart). Other users may see
  an older cart for a few ms, which is fine for a cart;
* a failover can lose the last acknowledged writes (async replication);
  checkout reads the primary;
* token revocation is **eventual** with a pushed deny list (the pub/sub
  delay) and immediate with the store lookup;
* config and price caches are **bounded stale**: prices by an invalidation
  over pub/sub plus a 60 s TTL in case a message is lost, config by a 5 s
  TTL only. While the store is down, the last config stays in use.

### 3. Failure handling

| failure | how detected | mitigation | test |
|---|---|---|---|
| session on another instance (logged out) | `session_lookups_total{result="miss"}` rising with fleet size | sessions in the store or a signed token | `bug_stateful_session_logs_user_out_behind_round_robin` |
| cart items on another instance | broken checkouts, items missing | cart in the store, atomic update | `bug_cart_items_vanish_on_another_instance` |
| rate limit multiplied by the fleet | `rate_limited_total` flat while traffic grows | sliding window in the store | `bug_local_rate_limit_multiplied_by_instance_count` |
| upload 404 on another instance | `upload_get` 404s | object storage | `bug_upload_404_on_other_instance` |
| cron runs once per instance | `cron_runs_total` = ticks x instances | lease + fencing, or claim per tick | `bug_cron_runs_once_per_instance` |
| zombie leader runs a tick twice | two runs per tick | fencing token and tick, both checked by the sink | `bug_leader_lease_without_fencing_runs_job_twice`, `bug_old_leader_that_wakes_first_makes_the_tick_run_twice` |
| leader without a token after a store error | no run at all for many ticks | holder and token in one atomic step | `bug_store_error_leaves_a_leader_without_a_fencing_token` |
| no run after the leader has left | `cron_runs_total` flat for a tick | hand the lease back on a graceful stop | `bug_cron_tick_skipped_after_the_leader_left_gracefully` |
| notification missing on another instance | a socket that stays quiet after a cart change | pub/sub fan-out | `bug_pubsub_missing_notification_on_other_instance` |
| stale price after a change | price differs by instance | invalidation by pub/sub + TTL | `bug_stale_local_price_cache_after_update` |
| config drift | `instance_config_version` differs | config in the store, cached 5 s | `bug_local_config_drift_after_change` |
| deploy or scale-in loses sessions and carts | `lostInMemory` in the stop log | nothing in the process | `bug_deploy_loses_sessions_and_carts` |
| hard kill cuts in-flight requests | `requests_cut_total`, `lb_refused_total` | graceful drain | `bug_hard_kill_loses_inflight_requests_on_deploy` |
| crash during a payment | 502 on checkout, then an empty cart | the order stays with the cart until it is paid | `bug_checkout_cut_during_payment_loses_the_cart`, `bug_checkout_cut_by_a_stopped_instance_loses_the_cart` |
| item added while a checkout runs is deleted | item acknowledged, in no order | take the cart in one atomic step | `bug_item_added_while_checkout_takes_the_cart_is_deleted` |
| scale-in of an instance that is still booting | `lb_refused_total` | stop it at once, never let it get ready | `bug_scale_in_of_a_booting_instance_refuses_requests` |
| listener closed before readiness | `lb_refused_total` during deploys | readiness false first | `bug_close_listener_before_readiness_refuses_requests` |
| pre-stop shorter than detection | `lb_refused_total` | pre-stop longer than checks x threshold | `bug_prestop_shorter_than_health_check_window_refuses_requests` |
| logged-out token still accepted | `session_lookups_total{result="revoked"}` stays 0 | deny list | `bug_logged_out_token_still_accepted_without_deny_list` |
| logged-out token accepted by a new instance | replay accepted after a scale-out or deploy | list also in the store, read at start | `bug_logged_out_token_accepted_by_an_instance_started_later` |
| deny entry expires before the token | replay accepted near expiry | TTL = exp + skew | `bug_deny_list_entry_expires_before_token_with_clock_skew` |
| key retired too early | `session_lookups_total{result="invalid"}` spike after rotation | retire one token lifetime later | `bug_rotated_key_retired_too_early_logs_everyone_out` |
| `alg: none` token accepted | (none: it would just work) | insist on HS256 | `bug_token_alg_none_accepted` |
| stale cart from a replica | stale reads (cart without the item just added) | client-carried version, returned by every write | `bug_stale_cart_read_from_lagging_replica`, `bug_ordered_items_still_in_the_cart_after_checkout` |
| resharding loses sessions | `session_lookups_total{result="miss"}` spike after a resize | hash ring, copy then switch | `bug_modulo_sharding_moves_most_sessions_on_resize` |
| cart version means nothing on the new shard | empty carts just after a resize | new shard counts on above the old ones, replica read only after the copy | `bug_cart_looks_empty_after_a_resize_although_the_version_was_sent` |
| store down | `store_errors_total`, 503s | failover, tokens for auth, fail-open limiter | `bug_rate_limit_fails_closed_when_store_down`, load test outage table |
| only the pub/sub channel is down | `pubsub_publish_failed_total` | the write still answers 200 | `bug_saved_write_answered_503_when_only_the_channel_is_down` |
| expired entries pile up | memory grows | every write also checks two other keys, caches are swept and capped | `bug_expired_state_is_never_freed` |
| malformed request target (`GET //`) | the process exits | parse it inside the error handling, answer 400 | `bug_malformed_request_target_kills_the_process` |
| client chooses its own IP | rate limit without effect | the last `X-Forwarded-For` entry | `bug_client_picks_its_own_ip` |
| empty admin token | admin calls without a secret | empty counts as unset | `bug_empty_admin_token_lets_everyone_in` |
| hot key | `session_store_hottest_key_share` | local cache with TTL | example 4 |

### 4. Observability

`GET /metrics` (Prometheus text format) includes:

* `http_requests_total{route,status}`, `http_request_duration_seconds{route}`
  (histogram), `inflight_requests`, `ready`
* `instance_requests_total{instance}`, `instances{state}` (ready,
  draining), `instance_config_version{instance}`
* `session_lookups_total{result}` (hit, miss, revoked, invalid)
* `store_round_trips_total`, `object_store_requests_total`,
  `store_errors_total`, `session_store_keys{shard}`,
  `session_store_ops_total{shard}`, `session_store_hottest_key_share`
* `rate_limited_total`, `rate_limit_fail_open_total`,
  `pubsub_publish_failed_total`
* `lb_refused_total`, `requests_cut_total`, `instances_drained_total`
* `cron_runs_total{instance}`, `notifications_delivered_total` (always 0
  in this service, which has no websocket endpoint)

The per-instance counters keep the last 64 instances that stopped, so what
an instance served between the last scrape and its end is not lost.

Every log line is one JSON object; request lines carry the request id
(taken from `X-Request-Id` when it is safe, otherwise a new one, and
echoed back) and the instance that answered. Real output (`LOG=1
PRESTOP_MS=500`: a login, an add to cart, a scale-in to 2 instances, then
SIGTERM; the first line, `listening`, is left out):

```json
{"ts":"2026-12-27T09:58:54.743Z","level":"info","msg":"request","service":"shop","mode":"stateless","requestId":"demo-1","method":"POST","route":"login","status":200,"instance":"i-1","ms":45.37}
{"ts":"2026-12-27T09:58:54.746Z","level":"info","msg":"request","service":"shop","mode":"stateless","requestId":"demo-2","method":"POST","route":"cart_add","status":200,"instance":"i-2","ms":1.08}
{"ts":"2026-12-27T09:58:54.778Z","level":"info","msg":"instance draining","service":"shop","mode":"stateless","instance":"i-4","inflight":0}
{"ts":"2026-12-27T09:58:54.778Z","level":"info","msg":"instance draining","service":"shop","mode":"stateless","instance":"i-3","inflight":0}
{"ts":"2026-12-27T09:58:55.078Z","level":"info","msg":"instance stopped","service":"shop","mode":"stateless","instance":"i-4","served":0,"cutInFlight":0,"lostInMemory":{"sessions":0,"carts":0,"files":0,"connections":0}}
{"ts":"2026-12-27T09:58:55.078Z","level":"info","msg":"instance stopped","service":"shop","mode":"stateless","instance":"i-3","served":0,"cutInFlight":0,"lostInMemory":{"sessions":0,"carts":0,"files":0,"connections":0}}
{"ts":"2026-12-27T09:58:55.079Z","level":"info","msg":"request","service":"shop","mode":"stateless","requestId":"demo-3","method":"POST","route":"admin","status":200,"instance":null,"ms":301.74}
{"ts":"2026-12-27T09:58:55.084Z","level":"info","msg":"signal","service":"shop","mode":"stateless","signal":"SIGTERM"}
{"ts":"2026-12-27T09:58:55.084Z","level":"info","msg":"sigterm: readiness false, still serving","service":"shop","mode":"stateless","inflight":0,"preStopMs":500}
{"ts":"2026-12-27T09:58:55.587Z","level":"info","msg":"stopped accepting connections","service":"shop","mode":"stateless","inflight":0}
{"ts":"2026-12-27T09:58:55.587Z","level":"info","msg":"drained, exiting","service":"shop","mode":"stateless","cutInFlight":0}
{"ts":"2026-12-27T09:58:55.587Z","level":"info","msg":"exit","service":"shop","mode":"stateless","code":0,"cutInFlight":0}
```

SLIs, SLOs and alerts:

| SLI | SLO | alert |
|---|---|---|
| availability (non-5xx share of requests) | 99.9% over 30 days | burn rate 14x over 1 h and 5 min: page |
| p99 latency of `cart_get` | under 50 ms over 30 days | p99 over 50 ms for 10 minutes |
| unexpected logouts: `session_lookups_total{result="miss"}` / lookups | under 0.1% | over 1% for 5 minutes (a store or resharding problem): page |
| refused or cut requests during deploys (`lb_refused_total`, `requests_cut_total`) | 0 | any increase: ticket, check pre-stop against health checks |
| store errors (`store_errors_total`) | under 0.01% of hops | any sustained rate for 1 minute: page |
| hottest key share (`session_store_hottest_key_share`) | under 15% (the cart-event channel alone is 10 to 13% here) | over 20% for 10 minutes; the gauge counts since the start, so for a fresh view alert on the rate of a counter per key |
| config versions in the fleet (`instance_config_version`) | one version within 10 s of a change | more than one version for 1 minute |
| limiter failing open (`rate_limit_fail_open_total`) | 0 | any: the shared limiter is not protecting the shop |
| cron runs per tick (`cron_runs_total` rate) | 1 per minute | more than 1 or 0 for 5 minutes |

### 5. Load test

`make load-test` runs (a) the simulation on a virtual clock, compared with
`tests/regression/golden/load_test.json`, and (b) a short real HTTP run.

(a) Deterministic. Shoppers arrive at 15/s from 0 s, 60/s from 60 s and
24/s from 180 s for 300 s; each does 10 steps (login, browse, add, view,
browse, add, view, add, view, checkout) with exp(4 s) think time, except that each
view right after an add comes 2 ms later (the page refreshes its cart
badge, on another instance); the
checkout calls a payment service for 80 ms. The fleet is **2 instances at
0 s, 8 at 55 s, 3 at 180 s**; round-robin balancer, health check every 2
s (out after 2 failures), pre-stop 5 s, boot 5 s. Store hop 0.25 ms +
exp(0.15 ms), 1% tail 2 to 12 ms; replica lag 0.5 ms + exp(1 ms), 1% 20
to 100 ms; CPU 1.5 ms + exp(1 ms) per request on one core per instance.
A bot sends 20 req/s from one IP (limit 20 per 10 s).

| config | requests | errors % | logged out | bad checkouts / items lost | stale cart reads % | sessions destroyed | bot req/s at 2 / 8 / 3 | store hops/req | p50 ms | p95 ms | p99 ms | load max/mean |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stateful, round robin | 228286 | 0 | 113818 | 1569 / 2061 | 26.13 | 29770 | 3.8 / 14.4 / 5.7 | 0.04 | 2.33 | 5.55 | 9.64 | 1 |
| stateful, sticky sessions | 112708 | 0 | 864 | 624 / 1119 | 2.26 | 4603 | 1.9 / 1.9 / 1.9 | 0.07 | 2.49 | 6.14 | 9.16 | 1.18 |
| stateless, session store | 109010 | 0 | 0 | 0 / 0 | 0 | 0 | 1.9 / 1.9 / 1.9 | 2.98 | 3.48 | 6.58 | 12.33 | 1 |
| stateless, session store, hard kill | 108894 | 1.03 | 0 | 0 / 0 | 0 | 0 | 1.9 / 1.9 / 1.9 | 2.95 | 3.48 | 6.58 | 12.37 | 1 |
| stateless, replica reads, no read-your-writes | 109010 | 0 | 0 | 0 / 0 | 11.46 | 0 | 1.9 / 1.9 / 1.9 | 2.98 | 3.48 | 6.58 | 12.33 | 1 |
| stateless, signed tokens | 110420 | 0 | 0 | 0 / 0 | 0 | 0 | 1.9 / 1.9 / 1.9 | 2.18 | 3.13 | 5.97 | 10.71 | 1 |

How to read it: round robin with in-process state logs people out on half
of all requests (the client logs in again and retries, which is why it
sends twice as many requests), loses 2,061 cart items and destroys 29,770
sessions when the fleet shrinks from 8 to 3. Those 2,061 items are only
what the 2,204 shoppers who got through the checkout missed: the other
8,649 of the 10,853 were logged out there twice in a row and never
completed one. Its local rate limit lets
the bot through at 3.8 req/s with 2 instances and 14.4 with 8. Sticky
sessions hide most of it until scale-in (864 logged out, 4,603 sessions
destroyed) and spread load unevenly (1.18x). The stateless fleet loses
nothing and keeps the bot at 1.9 req/s at any size; it pays 2.98 store
hops per request, about 1.2 ms on the p50 and 2.7 ms on the p99. Tokens
save 0.8 hops. Killing instances instead of draining them fails 1.03% of all
requests (refused or cut around the scale-in from 8 to 3). A checkout that
got no answer is settled after the run: an item that is neither ordered nor
still in the cart counts as lost. In the hard-kill row 119 checkouts got no
answer, and all their items are still there. Reading the cart from replicas
without the version check shows 11% stale carts.

Rolling deploy of 8 instances under 50 shoppers/s, starting at 30 s (one
instance at a time, the next only when the new one is in rotation):

| config | requests | errors | refused | cut in flight | logged out | items lost | sessions destroyed | p99 ms | deploy s |
|---|---|---|---|---|---|---|---|---|---|
| stateless, hard kill | 74099 | 1762 | 1756 | 6 | 0 | 0 | 0 | 12.29 | 47.3 |
| stateless, close listener first | 76471 | 1792 | 1792 | 0 | 0 | 0 | 0 | 12.31 | 47.4 |
| stateless, graceful drain | 74900 | 0 | 0 | 0 | 0 | 0 | 0 | 12.3 | 86.4 |
| stateful (sticky), graceful drain | 77608 | 0 | 0 | 0 | 1194 | 1427 | 4228 | 7.95 | 86.4 |

Three of the six requests that the hard kill cut were checkouts in the
middle of their payment. Their nine items are not lost, because the order
stays with the cart until it is paid.

Session store down for 10 s at 30 s (8 instances, 50 shoppers/s):

| config | requests | errors % | ok during outage % (login / browse / cart / checkout) | writes lost | items lost |
|---|---|---|---|---|---|
| session store, no failover | 46246 | 9.33 | 0 / 41.4 / 0 / 0 | 0 | 0 |
| signed tokens, no failover | 44400 | 8.25 | 100 / 43.1 / 0 / 0 | 0 | 0 |
| session store, replica promoted after 2 s | 45593 | 1.8 | 79.8 / 87.8 / 79.7 / 85.5 | 17 | 3 |

The store is a single point of failure for everything that needs it.
Tokens keep login working but the cart is still in the store; browse
works where the price is cached. A replica promoted after 2 s brings
errors down to 1.8% and loses the 17 writes that had not replicated, and
with them 3 cart items. How many depends on the moment: this crash came
while the replicas of two shards were in one of the slow 20 to 100 ms
tails.

(b) Real HTTP run, **machine-dependent** (one sample run on a shared
4-core machine; only correctness is checked): 16 concurrent clients take
600 shoppers from a shared list against 4 in-process instances with
replicas 5 ms behind; each shopper logs in, adds 3 items (each followed
at once by a cart read that sends `X-Cart-Version`), looks at a product
and checks out. At one third the fleet scales out to 7, at two thirds in
to 2 (each leaving instance drains).

| clients | shoppers | requests | req/s | p50 ms | p95 ms | p99 ms | instances seen | stale cart reads | bad checkouts |
|---|---|---|---|---|---|---|---|---|---|
| 16 | 600 | 5400 | 2553 | 4.64 | 15.07 | 22.52 | 7 | 0 | 0 |

```
stateful comparison: 100 shoppers, 900 requests, 43.33% answered 401, 87 bad checkouts
OK: 5400 requests from 600 shoppers while the fleet went 4 -> 7 -> 2 instances: all 200, no refused or cut request, every cart read saw the client's own writes (replicas 5 ms behind), every checkout ordered its 3 items, /metrics adds up
```

### 6. Capacity planning

From `src/capacity.js` (`capacity.json`): 20M daily users, 40 requests
each, peak 4x, 2.5 ms CPU per request at 60% target, 3 zones, 2.98 store
hops per request (measured), 40,000 ops/s planned per store shard, 10% of
users live at the peak, 200 B per session, 30% with a cart kept 7 days at
400 B, one replica, 25% of requests change a cart, 1.5 connections per
active user (counted as 2 instances per event), 0.2 logouts per user per
day, 15 minute tokens, 2% upload a 300 KB file a day.

| scale | peak req/s | instances (zone-safe) | store ops/s | shards | store GB | token MB/s | broadcast deliveries/s | targeted deliveries/s | deny list entries | uploads TB/year | rolling deploy |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1x | 37,037 | 233 | 110,370 | 3 | 34.4 | 7.2 | 2,157,407 | 18,519 | 166,667 | 43.8 | 24 at a time, 1.8 min |
| 10x | 370,370 | 2,316 | 1,103,704 | 28 | 344 | 71.9 | 214,444,444 | 185,185 | 1,666,667 | 438 | 232 at a time, 1.8 min |
| 100x | 3,703,704 | 23,150 | 11,037,037 | 276 | 3,440 | 718.5 | 21,435,185,185 | 1,851,852 | 16,666,667 | 4,380 | 2,315 at a time, 1.8 min |

The instances scale linearly and need nothing new. The store grows in
shards, the broadcast fan-out grows with events times instances (21
billion deliveries per second at 100x is not a plan), and the token
overhead becomes real bandwidth.

### What changes at 10x and 100x

At **10x** (370,000 req/s peak, 2,316 instances):

* the session store is a **cluster of 28 shards**: resharding becomes a
  routine operation, so it must copy before switching, and the client
  library must follow slot or ring changes (Redis Cluster uses 16,384 hash
  slots for this);
* **pub/sub broadcast stops working**: 214 million deliveries per second,
  almost all thrown away. Route cart events by user (a channel per user
  shard, or a connection registry that maps users to instances);
* **pipeline the hops**: the session and cart reads in one round trip, or
  a token for auth, to keep the p99;
* **config and deny lists are pushed**, never read per request; the stored
  deny list that new instances read (100 MB here) is split over several
  keys; the hot key share is an alert;
* deploys move 232 instances at a time; the pre-stop and health check
  settings are fleet-wide policy, tested in CI against the balancer's
  real detection window.

At **100x** (3.7 million req/s, 23,150 instances):

* the store is split **per region**, with sessions homed in the user's
  region (a session read across regions costs tens of ms); a user who
  moves region is redirected or migrated;
* **tokens for auth become attractive** (no hop, no cross-region read),
  with short lifetimes, refresh tokens in the store and a pushed deny
  list; the 719 MB/s of token bytes argues for keeping claims minimal;
* carts move to a **database** with its own replication and sharding
  (3.4 TB with replicas is past a comfortable in-memory store), with the
  in-memory store as a cache in front of it;
* the cron leader becomes a **job queue** with idempotent workers; one
  leader for 23,000 instances is a bottleneck and a risk;
* uploads (4.4 PB a year) need lifecycle rules, a CDN in front and
  direct-to-storage uploads with pre-signed URLs instead of passing
  through the shop.

## API

All JSON. Sessions come as `Authorization: Bearer <session>` or the
`session` cookie; the cart version as `X-Cart-Version` or the `cv` cookie.
Every response has `X-Request-Id` and, when an instance answered,
`X-Instance`. Two shortcuts are for the demo on localhost only: a login
asks for no password, and the `session` cookie has no `Secure` flag, which
it needs as soon as the service is reached over https.

| method and path | body | answer |
|---|---|---|
| `POST /login` | `{"user":"ann"}` | `{"user","instance","session"}`, sets the `session` cookie |
| `GET /whoami` | | `{"user","instance","configVersion"}` or 401 |
| `POST /logout` | | `{"loggedOut":true,"revoked":bool}` |
| `GET /cart` | | `{"user","items":[...],"from":"primary"/"replica"}` |
| `POST /cart/items` | `{"sku":"sku-42"}` | `{"items","cartVersion"}`, sets `X-Cart-Version` and `cv` |
| `POST /checkout` | | `{"ordered":[...],"order":"<id>"}`, sets `X-Cart-Version` and `cv`; waits `PAYMENT_MS` for the fake payment; after a 502, ask again: the same order is finished; 409 on an empty cart |
| `GET /products/{sku}` | | `{"sku","price","cached"}` |
| `PUT /products/{sku}` | `{"price":4999}` | admin: change a price (invalidates every cache) |
| `POST /uploads` | `{"name","content"}` | 201 `{"id","name","size"}`, content up to 64 KB |
| `GET /uploads/{id}` | | `{"id","name","content"}`, or 404 |
| `GET /health` | | liveness: `{"status":"ok","mode","instances","draining"}` |
| `GET /ready` | | readiness: 200, or 503 while draining |
| `GET /metrics` | | Prometheus text |
| `GET /admin/instances` | | the fleet: ready, accepting, in flight, served, config version |
| `POST /admin/scale` | `{"instances":6}` | boot or drain instances (1 to 32), graceful |
| `POST /admin/cron` | `{"tick":1}` | run one reminder tick on every instance: `{"tick","runs","mode"}`; a tick that has run is not run again |
| `PUT /admin/config` | `{"rateLimit":10}` | change the shared config |

Admin routes need `X-Admin-Token` (default `dev-admin-token`, set
`ADMIN_TOKEN`). Errors: 400 bad body or request target, 401 no or unknown
session, 403 no admin token, 404 unknown route or file, 409 empty cart at
checkout, 413 upload over 64 KB or body over 128 KB, 429 rate limited, 502
the instance refused or cut the request, 503 store down or no instance in
rotation.

## How to run

```bash
make test        # unit, integration and regression tests (10 to 30 s)
make run         # the shop on http://127.0.0.1:18132 (MODE=stateful or MODE=tokens to compare)
make run-all     # every worked example, then a smoke check against port 18132
make load-test   # virtual-clock simulation (checked against its golden) and a real HTTP run
make golden      # regenerate tests/regression/golden/*.json (only when a change is intended)
```

Environment for `make run` / `node src/index.js`: `PORT` (18132), `HOST`,
`MODE` (`stateful`, `stateless`, `tokens`), `INSTANCES` (4), `PAYMENT_MS`
(50), `PRESTOP_MS` (2000), `DRAIN_TIMEOUT_MS`, `RATE_LIMIT` (20 per 10 s),
`REPLICA_LAG_MS` (0; 300 makes the stale read easy to see with curl),
`CRON_MS` (0 = no reminder job; 60000 for one tick a minute),
`ADMIN_TOKEN`, `TRUST_FORWARDED_FOR=1` (behind exactly one trusted proxy:
the client IP is the last entry of `X-Forwarded-For`, the one the proxy
added; the entries before it are whatever the client wrote), `LOG=1`. An
empty variable counts as unset.

With `make run` in another terminal:

```bash
B=http://127.0.0.1:18132

# Log in, add an item, read the cart, check out (each on another instance: see X-Instance)
S=$(curl -s -X POST $B/login -H 'content-type: application/json' -d '{"user":"ann"}' | sed -n 's/.*"session":"\([^"]*\)".*/\1/p')
curl -si -X POST $B/cart/items -H "authorization: Bearer $S" -H 'content-type: application/json' -d '{"sku":"sku-42"}'
#   x-instance: i-2
#   x-cart-version: 2          (a log position of the cart's shard: yours may be a little higher)
#   {"items":1,"cartVersion":2}
curl -s $B/cart -H "authorization: Bearer $S"
#   {"user":"ann","items":["sku-42"],"from":"replica"}
curl -s -X POST $B/checkout -H "authorization: Bearer $S"
#   {"ordered":["sku-42"],"order":"wAa_Y9cr0tXzz7dclMrhNg"}

# Scale in to 2 (the leaving instances drain), run one cron tick
curl -s -X POST $B/admin/scale -H 'x-admin-token: dev-admin-token' -H 'content-type: application/json' -d '{"instances":2}'
#   {"booted":[],"drained":["i-4","i-3"],"instances":["i-1","i-2"]}
curl -s -X POST $B/admin/cron -H 'x-admin-token: dev-admin-token' -H 'content-type: application/json' -d '{"tick":1}'
#   {"tick":1,"runs":1,"mode":"leader"}
curl -s $B/metrics | grep -E '^(instances|session_lookups_total|instances_drained_total|lb_refused_total)'
```

To see the bugs, restart with `MODE=stateful make run`: `GET /whoami`
with a fresh session answers 401 on three requests out of four, and
`POST /admin/cron` reports `"runs":4`. With `REPLICA_LAG_MS=300 make run`,
`GET /cart` right after an add shows `"items":[]` unless you send
`-H "x-cart-version: <the version>"`. To watch the drain, start the
server with `node src/index.js` and send it `kill -TERM <pid>`: the JSON
log shows readiness false, the listener closing and `drained, exiting`.

## Tests

`make test` runs 137 tests in 10 to 30 seconds, depending on the machine. They
are deterministic: the simulation and the worked examples run on a
virtual clock with seeded random numbers; the HTTP tests bind port 0 and
never assert on speed.

* `tests/unit/` (70): the hash ring and key movement (`hash.test.js`), the
  store (TTLs, replication order and lag, atomic update, pub/sub, outage,
  crash and failover, rebalancing, hot keys: `store.test.js`), tokens
  (tampering, `alg: none`, skew, rotation, size: `tokens.test.js`), the
  instance in every mode (`app.test.js`), the fleet (round robin, health
  checks, shutdown modes, rolling deploy: `cluster.test.js`), the
  simulation (`simulation.test.js`), metrics (`observability.test.js`)
  and the capacity plan (`capacity.test.js`).
* `tests/integration/` (21): the real server on port 0 in every mode, the
  stateful bugs over HTTP, read-your-writes with a 60 s replica lag, scale
  in and out, rate limit, bad requests, request ids and JSON logs,
  `/metrics`, and the bugs that need HTTP
  (`bug_malformed_request_target_kills_the_process`,
  `bug_checkout_cut_by_a_stopped_instance_loses_the_cart`,
  `bug_client_picks_its_own_ip`, `bug_empty_admin_token_lets_everyone_in`)
  (`http.test.js`); the real process on SIGTERM: readiness
  false, the in-flight checkout finishes, new connections refused, exit 0,
  and a second signal exits 1 (`sigterm.test.js`); a small real load run
  (`load.test.js`).
* `tests/regression/` (45): every worked example and the load simulation
  against their golden files, with the README's headline claims
  (`golden.test.js`), and one test per bug (`bugs.test.js`):
  `bug_stateful_session_logs_user_out_behind_round_robin`,
  `bug_cart_items_vanish_on_another_instance`,
  `bug_local_rate_limit_multiplied_by_instance_count`,
  `bug_upload_404_on_other_instance`, `bug_cron_runs_once_per_instance`,
  `bug_pubsub_missing_notification_on_other_instance`,
  `bug_stale_local_price_cache_after_update`,
  `bug_local_config_drift_after_change`,
  `bug_deploy_loses_sessions_and_carts`,
  `bug_hard_kill_loses_inflight_requests_on_deploy`,
  `bug_close_listener_before_readiness_refuses_requests`,
  `bug_prestop_shorter_than_health_check_window_refuses_requests`,
  `bug_logged_out_token_still_accepted_without_deny_list`,
  `bug_deny_list_entry_expires_before_token_with_clock_skew`,
  `bug_rotated_key_retired_too_early_logs_everyone_out`,
  `bug_token_alg_none_accepted`, `bug_stale_cart_read_from_lagging_replica`,
  `bug_modulo_sharding_moves_most_sessions_on_resize`,
  `bug_leader_lease_without_fencing_runs_job_twice`,
  `bug_rate_limit_fails_closed_when_store_down`,
  `bug_checkout_cut_during_payment_loses_the_cart`,
  `bug_item_added_while_checkout_takes_the_cart_is_deleted`,
  `bug_ordered_items_still_in_the_cart_after_checkout`,
  `bug_logged_out_token_accepted_by_an_instance_started_later`,
  `bug_cart_looks_empty_after_a_resize_although_the_version_was_sent`,
  `bug_cron_tick_skipped_after_the_leader_left_gracefully`,
  `bug_old_leader_that_wakes_first_makes_the_tick_run_twice`,
  `bug_store_error_leaves_a_leader_without_a_fencing_token`,
  `bug_saved_write_answered_503_when_only_the_channel_is_down`,
  `bug_expired_state_is_never_freed`,
  `bug_scale_in_of_a_booting_instance_refuses_requests`.

The images are drawn by
`system-design/tools/diagrams/scalability_stateless_services.py` from the
golden files: `python3 system-design/tools/render_diagrams.py --only
scalability/stateless-services`.

## Further reading

* The Twelve-Factor App, factors III (Config) and VI (Processes):
  https://12factor.net/
* RFC 7519, JSON Web Token: https://datatracker.ietf.org/doc/html/rfc7519
* RFC 8725, JSON Web Token Best Current Practices:
  https://datatracker.ietf.org/doc/html/rfc8725
* Martin Kleppmann, "How to do distributed locking" (fencing tokens):
  https://martin.kleppmann.com/2016/02/08/how-to-do-distributed-locking.html
* Martin Kleppmann, *Designing Data-Intensive Applications*, chapter 5
  (replication lag, read-your-writes) and chapter 8 (process pauses).
* Kubernetes, pod termination and probes:
  https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/
* Redis Cluster specification (hash slots, resharding):
  https://redis.io/docs/latest/operate/oss_and_stack/reference/cluster-spec/
* In this repo: [sticky-sessions](../sticky-sessions/),
  [auto-scaling](../auto-scaling/), [load-balancing](../../load-balancing/),
  [distributed-cache](../../distributed-cache/),
  [rate-limiting](../../rate-limiting/),
  [consistent-hashing](../../consistent-hashing/),
  [leader-election](../../leader-election/), [sharding](../../sharding/).

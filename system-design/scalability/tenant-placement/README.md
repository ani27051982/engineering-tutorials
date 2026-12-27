# Tenant placement (Node.js)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-scalability-tenant-placement.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

An invoicing service has a thousand customers. Most of them are small: a bakery, a dentist, two people with a van. They share a few
servers, and that is why the service is cheap. One customer is a chain of shops. One evening it opens a web shop, and from then on
it sends ten times as many invoices as the day before. The bakery is on the same server. The bakery now waits for two seconds and
gets an error, because of somebody it has never heard of.

The opposite is easy to build as well: a server for every customer. Nobody disturbs anybody. In this lesson that costs $130,640 a
month instead of $5,550, and on average the servers use 1.3% of their CPU.

So the question is not "shared or separate". It is: **who lives where, who decides that, and when does somebody move?** The answer
is called *placement*. This lesson builds a service that measures what each customer uses, works out what size to plan for, puts
customers on servers so that no resource runs out, notices who has outgrown their place, and moves them while they work.

There are three words that you will meet in other texts. A **silo** is a customer with their own servers. A **pool** is many
customers on the same ones. A **bridge** is a mixture. From here on this page says **own**, **shared** and **mixed**.

It uses ideas from other lessons and does not teach them again: [API gateway](../../patterns/api-gateway/) (the front door),
[stateless services](../stateless-services/) (why any gateway can take any request), [rate limiting](../../rate-limiting/), [circuit
breaker](../../patterns/circuit-breaker/) and [idempotency keys](../../patterns/idempotency-keys/).

**How this differs from its neighbours.**

* [Sharding](../../sharding/) splits *data* over databases so that it fits, usually by a hash, and asks what to do with one key that
  is too busy. Here every customer has a *size*, in four resources, and a person or a program looks at the sizes before it decides.
  Only a customer who is too big for any server is split.
* [Bulkhead](../../patterns/bulkhead/) limits what one tenant can take from a pool of workers, *where they are*. That protects the
  neighbours. It does not help the one who is limited. Here the cap is the first minute of the story, and a better place is the end
  of it.
* [Cell-based architecture](../cell-based-architecture/) puts a whole product into each cell so that a failure stays small, and
  fills the cells by number. It has the lesson about moving a customer online, with a network that loses messages. The move here is
  the smallest correct one. The two fit together: placement works inside a cell.
* [Partitioning and rebalancing](../partitioning-rebalancing/) moves *key ranges* that all look alike, and nobody notices which
  range is where. A customer has a contract, a bill, a time zone and a neighbour.

**What is real and what is simulated.** Real code: the gateway with logins and limits, the router with its map and breakers, the
signed calls, the servers with their fair queue, the database with its row filter, the meter, the sizer, the planner, the map
store with its journal, and the mover. In the running service they talk HTTP over loopback ports. Simulated: all of them live in
one process, so "a server" is a port with a queue. The servers measure what they can: the CPU time of each request, and the disk
from the number of rows. How much memory and how many connections a customer holds they cannot tell, so these two stay as they
were booked at the sign-up, until you book others (`platform.store.book`). The databases are tables in memory; they survive the
crash of a server and not the end of the process. The work of a request is a pause and not arithmetic. **The copy of a customer on
a second server is only room that is kept free.** No data is written there; that belongs to
[replication](../../databases/replication-read-replicas/). When a server dies here, its customers wait until it is back. Examples
1, 6 and 8 run the real code on a virtual clock with a network in memory. Examples 2, 3, 4, 7 and 9 plan with the real planner and
the real packing for a thousand invented customers. Example 5, the day and the night are queue models with the real queue,
limiter, meter and planner in them. Prices, sizes, latencies and copy speeds are chosen, not measured.

![Tenant placement: customers go through an API gateway with a signed login and a limit for each customer to the tenant router, which finds the server in a map in memory and calls it through a breaker; shared servers host many customers behind a fair queue, own servers host one, and each has its own database with a filter on every read; below, the usage meter feeds the sizer, the planner and the versioned map store with its journal, from which the mover copies, fences and opens customers with signed commands, and operators look and act through an admin API with its own logins](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`scalability_tenant_placement.py`](../../tools/diagrams/scalability_tenant_placement.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [scaling](docs/scaling.svg)). Every number in the images is read from the golden files.*

## The problem

1. **Customers are not alike.** Of the thousand customers here, the ten largest do 23% of the work. The largest needs 58% of a
   shared server, the smallest almost nothing. An average customer does not exist.
2. **A shared server is as good as its worst neighbour.** Without protection, one customer who sends too much makes all others wait,
   and they did nothing wrong.
3. **Protection is not help.** A limit saves the neighbours. The customer who is limited is the one who has just become your
   largest, and they get errors.
4. **A server is full before it looks full.** The CPU is at 3% and no more connections can be opened. A plan that looks at CPU only
   does not see that coming.
5. **Moving is expensive and dangerous.** Gigabytes have to be copied while they change. A plan that is a little better and moves
   everybody is worse than one that moves nobody.
6. **The most frightening mistake is a small one.** One query without `WHERE tenant = ...`, and a customer reads the books of
   another. On shared servers this mistake is always one line away.

## When to use it, and when not to

Use it when:

* customers are companies, or anything else with a name, and their sizes differ by a factor of a hundred or more;
* some of them grow quickly;
* servers cost enough to matter, so one for each is not an option;
* a few customers pay for a place of their own, or have to have one.

Do not use it, or not yet, when:

* **there are few customers, and they are of one size.** Ten equal customers on two servers need a list in a file, not a planner.
  Write down who is where, and look at it once a month;
* **a rule demands separate servers for everybody.** If the law or the contract says so, there is nothing to decide. Spend the time
  on starting and updating a thousand servers without hands, and use the smallest ones there are;
* everything fits on one server with room to spare. Put the customer's name into every row and every index today, and move nobody
  until you must. That one column is what makes all of this possible later.

### Requirements

Functional: customers write, read, list and sum up their invoices. New customers are put on the server that you name
(`platform.signUp`; there is no request for it). The system measures each one, proposes moves, carries them out, splits a customer
who fits nowhere, and closes servers that are no longer needed. Operators can look at everything, move somebody by hand, and stop
the planning.

Non-functional (all checked in this lesson):

| Requirement | Target | Where |
|---|---|---|
| rows of another customer that anybody can read or change | 0, also with a wrong query | example 1, `nobody reads or changes what belongs to somebody else, whatever they send` |
| acknowledged writes that are lost or doubled | 0, whenever a mover or a server dies | example 6, the property test |
| calls to the planner or the map store during a request | 0, as long as the map is right | `asks the server of the customer, and never the map store` |
| neighbours who are refused when one customer grows tenfold | 0 | the night, the failure test |
| pause for a customer who is moved | the time from the fence to the open server: 10 ms in example 6 | example 6 |
| booked share of a server after a planned move | at most 70% of its fullest resource | `random cases: everybody has one place, no server is above its limit, and the order is bound <= optimum <= rule` |
| moves when nobody grows | none, after finitely many rounds | the property test |

## Architecture

```mermaid
flowchart LR
    C[Customers] -->|signed login| G[API gateway<br/>login, limit per plan,<br/>body, deadline, request id]
    subgraph SERVING["serving: the way of every request"]
        G --> R[Tenant router<br/>map in memory]
        R --> B1[Breaker] -->|signed call| S1[Server s1, shared<br/>fair queue, cap]
        R --> B2[Breaker] -->|signed call| S2[Server s2, shared]
        R --> B3[Breaker] -->|signed call| S5[Server s5, own]
        S1 <--> D1[(Database s1<br/>row filter)]
        S2 <--> D2[(Database s2)]
        S5 <--> D5[(Database s5)]
    end
    subgraph PLACING["placing: no request waits for this<br/>while the map is right"]
        U[Usage meter<br/>4 resources, by hour] --> Z[Sizer<br/>percentile + headroom]
        Z --> P[Planner]
        P --> M[(Map store<br/>versions, journal)]
        M --> V[Mover]
        A[Admin API<br/>roles, audit log] --> M
    end
    S1 & S2 & S5 -->|what each customer used| U
    G -->|what was refused| U
    M -.->|new map, once a second| R
    V -->|copy, follow, fence, open| S1 & S2 & S5
    O[Operators] -->|own login| A
```

A customer is moved, and a request arrives in the middle:

```mermaid
sequenceDiagram
    participant C as Customer
    participant R as Router
    participant A as Old server
    participant B as New server
    participant V as Mover
    participant M as Map store
    V->>A: follow (snapshot, then a log)
    V->>B: the snapshot, then the log, until almost nothing is left
    V->>A: fence
    C->>R: write
    R->>A: write, epoch 1
    A-->>R: paused, nothing was done
    Note over R: waits 10 ms, tries again
    V->>B: the rest of the log, then: are both copies the same?
    V->>M: switch: the map says new server, epoch 2
    V->>B: open at epoch 2
    V->>A: forget the rows, keep the address
    R->>A: write, epoch 1
    A-->>R: moved to the new server, epoch 2
    R->>B: write, epoch 2
    B-->>C: done
```

### Where things are

| File | What it holds |
|---|---|
| [gateway.js](src/gateway.js), [limiter.js](src/limiter.js), [keys.js](src/keys.js) | the front door; limits by plan and place; all four signatures |
| [router.js](src/router.js), [breaker.js](src/breaker.js), [net.js](src/net.js) | from the customer to the server; what may be sent again |
| [server.js](src/server.js), [fair-queue.js](src/fair-queue.js) | one server; who is next, and the cap |
| [database.js](src/database.js), [invoicing.js](src/invoicing.js) | rows, the filter, the steps of a move; the product |
| [usage.js](src/usage.js), [sizer.js](src/sizer.js), [resources.js](src/resources.js) | what was used, what to plan for, what servers have and cost |
| [packing.js](src/packing.js), [planner.js](src/planner.js) | a new plan for everybody; who moves today, and where to |
| [placement-map.js](src/placement-map.js), [map-store.js](src/map-store.js), [mover.js](src/mover.js) | the map and what is booked; versions and journal; the move |
| [platform.js](src/platform.js), [admin.js](src/admin.js), [http.js](src/http.js), [index.js](src/index.js) | everything together; the operators; the doors; `make run` |
| [clock.js](src/clock.js), [errors.js](src/errors.js), [metrics.js](src/metrics.js), [log.js](src/log.js) | real and virtual time; "nothing was done" and "nobody knows"; what can be seen |
| [src/sim](src/sim/) | the thousand customers, the queue model, and the simulations |

## How it works

![Algorithms: fifteen servers filled with a thousand customers by CPU, with the connections beside them, and the servers that four packing rules need; the busy hours of a customer in Europe and one in Asia, and the servers needed for four ways to size; the slowest one percent of quiet customers next to a noisy one for five kinds of protection; and a move step by step with the rows on both servers and who accepts writes, followed by what happens when the mover dies](docs/algorithms.png)

### The request path

1. The **gateway** checks the signature of the login. The name of the customer is in it, and that is the only place where it is ever
   taken from. A header `X-Tenant` is not refused, it is simply never read. A body with a field that nobody knows is refused, so
   that a client who sends `tenant` finds out that it does nothing.
2. It takes a token from the customer's **bucket**. The size of the bucket comes from the plan *and* from the place: on a shared
   server an enterprise customer may send 60 requests a second, on their own server 2,000. Then the body is read, up to 16 KB, and
   the request gets a deadline of two seconds and an id.
3. The **router** looks into its map: customer, unit, server, epoch. It signs a call for this one server and sends it through the
   breaker of that server.
4. The **server** checks the signature, puts the request into the customer's line, does the work, and commits. In the same step as
   the commit it looks up whether the customer still lives here, at this epoch.

The map is a copy. Nobody asks the map store for a request, and if the store is away for a night, nothing changes for anybody who
has not just been moved. The copy may be old. That is allowed, because the server has the last word.

### An old map is not an error

| The server says | It means | The router |
|---|---|---|
| `moved` | the customer left; here is the new address | takes the address over and asks there |
| `not_here` | never heard of them, or another epoch | fetches a newer map and tries again |
| `paused` | they are being switched right now | waits 10 ms and tries again, until the deadline |
| connection refused | nobody took the request | asks for a newer map; if the server is still the right one: 503, with `Retry-After` |
| connection broke in the middle | nobody knows what was done | repeats a read once. A write gets a 502 |

The first four have something in common: **nothing was done.** So a write can be sent again as well, and the client does not notice.
In the last row nobody knows. Sending the write again could make two invoices, so the router does not. The client sends it again
with the same `Idempotency-Key`, and gets the first answer. The keys are stored with the rows, in the same commit, and they move
with the customer.

The router looks up the unit *before each attempt*, not once at the beginning. A customer can be split while a request waits. A sum
over "the customer" that was started with one unit and finished with two would be a wrong sum that looks right, so such a request
starts again from the beginning.

### The database adds the filter

The product's code never gets the tables. It gets a session that belongs to one customer:

```js
select(filter = () => true) {
  const tables = this.#db.rowSecurity ? [this.#db.invoices.get(this.#unit.name)] : this.#db.invoices.values();
```

`GET /reports/largest` has a query that forgot the customer, on purpose. It still gets only the rows of one customer. In PostgreSQL
this is called row level security, and it has a trap: the owner of a table is not bound by its policies, unless the table says
`FORCE ROW LEVEL SECURITY`. If the application logs in as the owner, all policies are there and none of them works. Superusers are
never bound.

### Whose turn is it?

With one waiting line for everybody, whoever sends most gets most. So each customer has a line of their own, and the next job comes
from the one who **has had the least work done** so far (stride scheduling). It counts work and not requests, or a customer with
heavy reports would get more than their part. Two details matter:

* somebody who was away has saved nothing up. When a customer comes back, their account starts at the level of the one served last.
  Without that, a customer who slept for an hour could keep all workers for themselves for a long time;
* beside the fair turn there is a cap: at most three quarters of the workers, and at most 40 waiting requests for one customer. The
  fair queue decides who is next. It does not say how long a line may get.

### Four resources, one number

A server has cores, memory, disk and connections, and they cannot be traded for each other. The share of a server that is taken is
the share of its **fullest** resource. Everything here is counted in that way, and three numbers steer the planner:

| Share | Name | Meaning |
|---|---|---|
| 70% | calm | no move of the planner fills a server above this. A sign-up and a move by hand may, up to 100% |
| 85% | act | above this a server is too full, and somebody has to go |
| 90% | emergency | after a server has died, the others may be this full |

### What size to plan for

The meter keeps two weeks, hour by hour, and the last ten minutes, minute by minute.

* **CPU**: the 95th percentile of the hours, plus 20%. If CPU is short for a while, requests wait a little.
* **Memory, disk, connections**: the highest value, plus 20%. When a disk is full, nothing waits. Everything stops.
* **Refused requests count**, also those that waited until their time was up. They are counted as work that the customer wanted.
  Otherwise somebody who is held at the limit looks exactly as large as the limit, is never moved, and stays at the limit for
  ever.
* **The last three minutes may raise the CPU at once, and only the long look may lower it.** Two weeks have 336 hours. After one
  night of ten times the work, their 95th percentile has not moved at all.

### Who moves, and where to

The planner looks at all servers in each round, and it proposes moves in this order:

1. A server is above 85% **in two rounds in a row**. One bad minute is not a reason to copy 50 GB. For that the rounds must be far
   enough apart: the CPU of the last three minutes is looked at, so `make run` has a round every three minutes, and two in a row
   see different minutes. (On a customer's first day nothing is booked smaller again, so there one bad minute can be enough. The
   night below looks every minute and would rather move once too often.)
2. **Who leaves?** If somebody on it is large enough for their own server (30% of a shared one), it is them. Otherwise it is
   whoever brings the server down to 70% for little copying: the best single customer, or one group of small ones that is put
   together by a rule of thumb. Each move also costs 5 GB on paper, for the risk, so that ten tiny moves are not free.
3. **Where to?** To the shared server that will be the fullest and still calm. The emptier ones stay free for somebody bigger. If
   there is none, to a new one. A large customer gets the smallest server on which they stay calm. If even the largest server is
   too small, the customer is split along their branches into few parts: the largest branch first, each to the part that has
   least.
4. A customer above the 30% line leaves a shared server even if it has room. They are held back by the limit for shared places, and
   their neighbours are one busy day away from trouble.
5. Whoever has moved is not picked again for a day when a shared server is too full. Whoever outgrows the shared places or their
   own server does not have to wait, and neither does anybody on a server that is closed.

**Why does it end?** A server is relieved only above 85%, and no move of the planner fills one above 70%. As long as nobody grows,
no move can be the reason for another one. Example 6 shows what happens with one number instead of two.

### Two planners, one gap

The planner only proposes. The **map store** decides, and it does not trust the planner. Every plan names the version of the map
that it was planned with. If somebody else was faster, it is refused as `stale`. The store also counts again: a server never gets
more than it has, the room for a copy is never on the same server or in the same zone, and a customer is in one move at a time. An
open move books its room *before* the first row is copied.

### The move

Copy, catch up, fence, switch. [Cell-based architecture](../cell-based-architecture/#moving-a-customer-in-four-steps) explains why
each step is there. In short:

* **Copy.** The old server keeps a snapshot and starts a log. The customer goes on writing.
* **Catch up.** The log is copied until 20 changes or fewer are left. Somebody who writes faster than we copy is not moved now.
* **Fence.** From this commit on the old server does nothing for the customer, reads included. The last changes go over, and both
  sides compare a fingerprint of the rows. If they differ, the move is called off. The fingerprint is a sum that each server keeps
  up to date with every write, so nobody counts rows while the customer waits. It finds a change that was lost on the way, and not
  a row that a broken disk has changed later.
* **Switch.** One commit in the map store: new server, new epoch, journal at `switched`. That commit is the answer to the question
  whether the customer has moved.

The journal always names a step before it is done. Each command that changes something carries a token of move, term and step, and
a server refuses an older token than the last one. A mover holds its move with a lease, and renews it after each piece that it has
copied. So a mover may die at any moment, and one that wakes up too late can do no harm. The next mover finishes what was copying
or switched, and calls off what was in between: opening the old server again takes one call, and the customer is waiting.

### Room for the customers of a dead server

For a customer on a shared server the map can name a second server, in another zone, on which **room is kept**. (Without one are
those who sign up or are moved by hand without naming one, and those for whom the planner has to open a server while no other has
room.) Only one server dies at a time. So one free space on a server is a promise to the customers of many others, and only the
largest of those promises counts. That is the whole trick, and example 9 says what it saves. Own servers share spare ones in the
same way.

### One customer who is too big

Every invoice belongs to a branch of the company, and each branch has its own invoice numbers. That second key is in the data from
the first day. A customer who fits on no server is cut along it: `acme/1` gets berlin, rome and oslo, `acme/2` the others. One
branch is still in one place, with real transactions. What crosses branches changes: a list or a total asks all parts, and moving an
invoice between branches on two servers is refused with 409, because one commit cannot do it.

## Data layout: three ways to share a database

The same question has to be answered inside a database. This lesson uses the first way.

| | Shared tables, a tenant column | A schema for each | A database for each |
|---|---|---|---|
| Who keeps customers apart | a filter on every query: row level security | names of tables | logins |
| One forgotten filter | shows everybody's rows, unless the database adds it | finds nothing, or the wrong schema if the search path was left behind | finds nothing |
| New column | one migration | 1,000 migrations for 1,000 customers | 1,000, on many machines |
| Tables on one server here | 20 | 71 customers with 20 tables each: 1,429 | the same, plus 71 catalogues |
| Connections | one pool for all | one pool, and the schema must be set for each request | a pool for each database: 71 customers x 2 gateways x 10 = 1,420, and an L server has 800 |
| Moving one customer | copy rows by tenant, with an index that begins with the tenant | dump and restore of a schema | the easiest: one database |
| Restore one customer from a backup | hard: pick the rows out of a copy | possible | easy |
| Fits | many small customers | up to some hundred customers with extra columns of their own | few, large, or with a rule that demands it |

A mixture works well: shared tables for the small ones, a database for each large one, and the same schema everywhere, so that
moving from one to the other stays a copy of rows. For that, every table has the tenant column, also where it "follows" from another
table, and every index and unique key begins with it.

## Worked examples

`make examples` runs all of them, prints the tables below and checks what this page says about them. The results are in
[tests/regression/golden](tests/regression/golden/), and a regression test compares them with this page.

### 1. Some requests, and who may see what (`one_request.json`)

`bolt` and `corner` are small and live on `s1`. `acme` has a server of its own, `s5`.

| Who | Sends | Status | Answer | The router asked |
|---|---|---|---|---|
| bolt | a new invoice, from a shared server | 201 | `{"id":"main-1","branch":"main","customer":"Mia","cents":1200,"state":"open","at":3}` | s1 as bolt, epoch 1 |
| bolt | the same again, with the same key | 200 | `{"id":"main-1","branch":"main","customer":"Mia","cents":1200,"state":"open","at":3}` | s1 as bolt, epoch 1 |
| acme | a new invoice, from a server of their own | 201 | `{"id":"main-1","branch":"main","customer":"Noor","cents":99000,"state":"open","at":11}` | s5 as acme, epoch 1 |
| corner | a new invoice, on the same server as bolt | 201 | `{"id":"main-1","branch":"main","customer":"Omar","cents":500,"state":"open","at":15}` | s1 as corner, epoch 1 |
| bolt | a header that claims to be corner | 200 | `{"invoices":1,"cents":1200}` | s1 as bolt, epoch 1 |
| bolt | a body that claims to be corner | 400 | `bad_request` | nobody |
| bolt | a report whose query has forgotten the customer | 200 | `{"largest":[{"customer":"Mia","cents":1200}]}` | s1 as bolt, epoch 1 |
| bolt | a login that has ended | 401 | `login_expired` | nobody |
| bolt | a login in which the name was changed | 401 | `login` | nobody |
| bolt | an operator's login | 401 | `login` | nobody |
| bolt | after a move; the router has the old map | 200 | `{"invoices":1,"cents":1200}` | s1 as bolt, epoch 1, then s2 as bolt, epoch 2 |
| bolt | the next one | 200 | `{"invoices":1,"cents":1200}` | s2 as bolt, epoch 2 |
| bolt | 30 at once | 429 | 13 answered, 17 refused: rate_limit, retry after 1 s | s2 |
| somebody | straight to a server, without a signature | 401 | `unsigned` | s1 |
| somebody | corner's signed call, changed to bolt | 401 | `unsigned` | s1 |
| somebody | corner's signed call, sent to another server | 401 | `unsigned` | s2 |

* The key `k1` was used by `bolt` and by `acme`. Each has their own invoice: keys belong to a customer.
* The header changes nothing. The body with a foreign name is refused before any server is asked.
* The report has no filter in its query. With the filter of the database switched off, the same request answers
  `{"largest":[{"customer":"Omar","cents":500}]}`. That is the invoice of `corner`, shown to `bolt`.
* After the move the router still had the old map. `s1` did nothing and gave the new address. The next request went there directly.
  For all these requests together, the map store was asked 0 times.
* The last three rows are somebody who is inside the network already. A call is signed for one server and one customer, and is
  good until its deadline, for ten seconds at most.

### 2. Shared, own or mixed? (`three_models.json`)

A thousand customers use 26 cores on average. A shared server is an L: 8 cores, 32 GB of memory, 800 GB of disk, 800 connections,
$330 a month, and $40 for looking after it. The prices are inputs, in [resources.js](src/resources.js).

| Model | Servers | Money a month | Per customer | CPU in use, mean | Customers hit when a server dies: worst, mean | The smallest customer costs | The largest |
|---|---|---|---|---|---|---|---|
| all shared | 15 | $5,550 | $5.55 | 21.7% | 186, 66.7 | $2.79 | $283.16 |
| one server each | 1,000 | $130,640 | $130.64 | 1.3% | 1, 1 | $130 | $370 |
| mixed | 16 | $5,920 | $5.92 | 20.3% | 186, 62.5 | $1.92 | $370 |

**One server each costs 22 times as much as the mix.** The smallest server is far too large for most customers, and there is nothing
smaller to rent. That one customer is hit when a server dies, and not 186, is what the money buys. No model keeps room for a dead
server in this table; example 9 is about that.

**All shared is the cheapest, by 6%.** So why the mix? Because of what is not in this table: somebody large on a shared server is a
risk for all who live there. The next table moves the line between "shared" and "own". The last column counts the customers whose
server would be above 100% if only its largest customer doubled.

| Own server from | Own servers | Shared servers | Money a month | Customers one doubling away from trouble |
|---|---|---|---|---|
| 1% | 278 | 5 | $38,630 | 0 |
| 2% | 170 | 7 | $25,330 | 0 |
| 5% | 59 | 10 | $12,010 | 0 |
| 10% | 9 | 12 | $6,250 | 0 |
| 15% | 5 | 13 | $6,100 | 0 |
| 20% | 4 | 13 | $5,970 | 0 |
| 25% | 3 | 13 | $5,760 | 0 |
| 30% | 2 | 14 | $5,920 | 0 |
| 40% | 2 | 14 | $5,920 | 0 |
| 50% | 1 | 14 | $5,550 | 3 |
| 60% | 0 | 15 | $5,550 | 6 |

On the left the line costs money: 278 customers with own servers that they do not fill. From 10% to 40% almost nothing changes,
because there are few customers in between. Above 40% the risk begins. This lesson draws the line at 30%: far enough from the risk,
and only two customers need a server. **Draw this curve for your own customers.** The number 30% is good for these thousand and for
nobody else. The shape will be the same: expensive on the left, dangerous on the right, and a wide flat part in the middle where the
exact number does not matter.

The smallest customer costs $1.92 in one model and $2.79 in the other, and nothing about them is different. A server is paid for by
those who live on it, so the price depends on how full it is.

### 3. Packing (`packing.json`)

How many shared servers do they need, filled to 70%? The CPU alone needs 15, so no plan can do with fewer.

| Rule | 1,000 customers, as they came | the same, sorted by size | One case of 12 | 100 cases of 12: servers in all | Found the optimum |
|---|---|---|---|---|---|
| first fit | 15 | 19 | 6 | 464 | 57 times |
| best fit | 15 | 19 | 6 | 466 | 55 times |
| first fit, big ones first | 19 | 19 | 6 | 533 | 11 times |
| match the free room | 15 | 15 | 5 | 448 | 73 times |

**"Big ones first" is the usual advice, and here it is wrong.** It needs 19 servers instead of 15. The advice comes from boxes
with one dimension. Sorted by CPU, the large customers fill the first servers, and all who need many connections and little CPU
are left for the end. Eight of its last nine servers are full of connections, with CPU to spare. First come, first served mixes
them by accident. The last rule mixes them on purpose: it takes one server at a time and gives it whoever needs most of what is
still free there.

None of the rules is always right. In a hundred small cases, where every possibility can be tried, the best rule found the optimum
73 times. In the case that is shown, the lower bound says 4, the truth is 5, and it took 311 attempts to know. For a thousand
customers nobody can try everything, so compare a plan with the lower bound. If it is close, stop looking.

What happens to somebody who only looks at the CPU?

| Server | CPU | Memory | Disk | Connections |
|---|---|---|---|---|
| the worst server of a plan that looks at CPU only | 70% | 61% | 36% | 174% |
| 4 customers with many connections | 3% | 6% | 2% | 70% |

The plan looked perfect: 15 servers, each at 70% CPU or less. Three of them need more connections than they have. The second row is
the extreme: four customers whose software opens many connections and does nothing with them.

### 4. Average, percentile or peak? (`sizing.json`)

The same customers, packed by CPU only, with four different answers to "how big are they". Then each server is compared with what
its customers really used in 336 hours.

| Planned with | Servers, one time zone | Hours above 100% | Fullest hour | Servers, three time zones | Hours above 100% | Fullest hour |
|---|---|---|---|---|---|---|
| average | 5 | 363 | 188% | 5 | 131 | 127% |
| 95th percentile | 13 | 0 | 65% | 13 | 0 | 61% |
| peak | 18 | 0 | 53% | 18 | 0 | 43% |
| profile, hour by hour | 13 | 0 | 59% | 9 | 0 | 67% |

* **The average** knows no busy hour. 5 servers, 363 server-hours above 100%, and 188% in the worst one.
* **The peak** is safe, and it plans for a day on which everybody has their worst hour of two weeks at the same time.
* **The 95th percentile** needs 13 and was never above 65%. Nobody's worst hour is planned for, and that is fine, because the worst
  hours of many customers do not meet.
* **A profile** has 24 numbers instead of one, and adds them up hour by hour. If all customers live in one time zone, it helps
  nobody. With three time zones it needs 9 servers instead of 13.

Two customers from the picture above: one in Europe, one in Asia. Their peaks add up to 3.65 cores. The peak of their sum is 2.94.

The planner in this lesson uses the percentile and not the profile. 13 servers are the honest number for a system that is still
simple. A profile saves money as long as everybody keeps their hours, and it makes the plan harder to explain at three in the
morning.

### 5. The noisy neighbour (`noisy_neighbour.json`)

20 quiet customers send two requests a second each. One sends 200 for a minute, to a server that can do 80.

| The server has | Quiet: p50 | p99 | refused | Noisy: p50 | p99 | refused | Workers busy |
|---|---|---|---|---|---|---|---|
| no protection | 61,470 ms | 118,714 ms | 0% | 58,589 ms | 119,090 ms | 0% | 100% |
| cap per customer | 121 ms | 377 ms | 0% | 1,055 ms | 1,602 ms | 84.6% | 86% |
| fair queue | 109 ms | 333 ms | 0% | 104,445 ms | 149,799 ms | 0% | 100% |
| fair queue and cap | 106 ms | 334 ms | 0% | 804 ms | 1,434 ms | 79.8% | 99% |
| own server | 85 ms | 309 ms | 0% | 44,555 ms | 89,909 ms | 0% | 49% |

* **No protection:** everybody waits in one line, and it grows for a minute. The quiet ones wait as long as the noisy one.
* **A cap** (3 of 8 workers) helps the quiet ones at once. But it also holds when workers are free: 14% of the server is idle while
  somebody is refused.
* **A fair queue** is better for the quiet ones and wastes nothing. For the noisy one it means a line without an end. Nobody waits
  150 seconds for an answer; it would have been kinder to say no.
* **Both together** are what the servers here do. With a fair queue behind it, the cap can be generous (6 of 8), so the server stays
  busy, and what cannot be done is refused in time.
* **An own server** is the best for the neighbours. For the noisy one it changes little: 200 requests a second are too much for that
  server as well. A new place must also be large enough.

### 6. Moving somebody who has outgrown their place (`moving.json`)

**When?** Three servers, busy days and quiet nights, for two weeks. The planner may open servers and close them.

| Rule | Servers opened | closed | Moves in two weeks | GB | Moves of one customer, at most |
|---|---|---|---|---|---|
| act above 70%, fill up to 70% | 14 | 14 | 90 | 360 | 5 |
| act above 85%, fill up to 70% | 1 | 1 | 6 | 24 | 2 |
| the same, but only after two rounds in a row, and then a day of rest | 0 | 0 | 0 | 0 | 0 |

With one threshold a server is opened each morning and closed each night: 90 moves for nothing, and one customer was moved five
times. A gap between "too full" and "filled up to" removes most of it. Looking twice and a day of rest remove the last six, which
came from single bad hours.

**Who?** `s1` is at 90%: one big customer with 20%, fourteen small ones with 5% each and 3 GB. The cost is the GB plus 5 for each
move.

| The big one has | Move the big one: GB, moves, cost | Move four small ones | The planner moves |
|---|---|---|---|
| 10 GB | 10, 1, 15 | 12, 4, 32 | big, another to new-1, other to new-2 |
| 60 GB | 60, 1, 65 | 12, 4, 32 | small-1, small-10, small-11, small-12, another to new-1, other to new-2 |

A big customer with little data goes. If they have 60 GB, four small ones are cheaper. (`another` and `other` live on the other two
servers and need exactly 30%, so in this scene they get servers of their own.)

**How?** `acme` has 5,000 invoices and 20 clients that go on writing.

| Time | Step | The map says | Rows on s1 | Rows on s3 | Accepts writes | Acknowledged since the start |
|---|---|---|---|---|---|---|
| 0 ms | the move is in the journal | s1 | 5,228 | 0 | s1 | 0 |
| 2 ms | 1. copy: room is made | s1 | 5,231 | 0 | s1 | 3 |
| 4 ms | 1. copy: the snapshot is taken | s1 | 5,234 | 0 | s1 | 5 |
| 8 ms | 1. copy: the first page has arrived | s1 | 5,236 | 500 | s1 | 9 |
| 52 ms | 2. caught up: time to switch | s1 | 5,282 | 5,281 | s1 | 55 |
| 54 ms | 3. the old server is fenced | s1 | 5,284 | 5,281 | nobody | 57 |
| 62 ms | 3. the map has changed | s3 | 5,284 | 5,284 | nobody | 57 |
| 64 ms | 3. the new server is open | s3 | 5,284 | 5,284 | s3 | 57 |
| 66 ms | 4. the old server forwards | s3 | 0 | 5,284 | s3 | 57 |
| 66 ms | done | s3 | 0 | 5,284 | s3 | 57 |

The rows on `s3` follow the ones on `s1` until the fence. For 10 ms nobody accepts writes, the reads wait too, and nobody sees an
error: the slowest request took 10 ms during the move, and 10 ms before it. The length of the pause does not depend on how much data
there is. It depends on how many changes are left at the fence, and on the network.

That is easy to break. In an earlier version of this lesson both servers went through all rows behind the fence, to compute the
fingerprint. The virtual clock did not show it, because computing takes no time there. Over real HTTP the pause was 0.7 seconds
with 100,000 rows and 2.7 seconds with 400,000, longer than a request may wait, and the neighbours on both servers waited as well.
With sums that are kept up to date it is less than 10 ms with either.

**And if the mover dies?** It has 18 steps. Here it dies after each of them, once, and another mover finds the journal after the
lease of one second.

| The journal says | The mover died after | Runs | The next mover | Customer lives on | Slowest request | Refused | Lost | Doubled |
|---|---|---|---|---|---|---|---|---|
| copying | claim, stage, follow, page, import, changes | 9 | finishes it | s3 | 22 ms | 0 | 0 | 0 |
| switching | writing switching, fence, changes, digest | 5 | calls it off | s1 | 1,040 ms | 0 | 0 | 0 |
| switched | switch, open, leave | 3 | finishes it | s3 | 1,058 ms | 0 | 0 | 0 |
| finished | writing done | 1 | has nothing to do | s3 | 22 ms | 0 | 0 | 0 |

If it dies behind the fence, the customer waits for the lease and for the next mover, about a second. That is the price of a short
lease and a clear journal; a long lease is a long wait. `make run` has a lease of ten seconds and a sweep every five, so there it
can be a quarter of a minute, and requests end with a 504 after their two seconds. Nothing is lost, doubled or refused in any of
the 18 runs.

### 7. A perfect plan, or a few good moves? (`repacking.json`)

Customers leave, and servers get holes. A new plan for everybody needs fewer servers. So does closing one server after the other.

| Customers who left | Servers, fullest resource: min, mean, max | New plan for all: servers | moves | GB | GB per server saved | One by one: servers | moves | GB | GB per server saved |
|---|---|---|---|---|---|---|---|---|---|
| 10% | 15: 55%, 64%, 70% | 14 | 795 | 1,605 | 1,605 | 14 | 62 | 115 | 115 |
| 20% | 15: 47%, 58%, 69% | 13 | 687 | 1,441 | 721 | 13 | 125 | 211 | 106 |
| 35% | 15: 11%, 46%, 68% | 10 | 546 | 1,145 | 229 | 10 | 212 | 369 | 74 |

Both end with **the same number of servers**. The new plan moves almost everybody, because it does not care where they are now. A
server saved for $370 a month is worth copying 74 to 115 GB. For 1,605 GB, and 795 customers with a pause each, it is not.

`make examples` prints the last row server by server. The planner takes the server with the least data, and only if its customers
fit on the others **and all of them stay calm**. Otherwise the next busy day would open the server again. `make run` does not close
servers by itself: `platform.tidy(maxGb)` is for a quiet night, with a budget.

### 8. One customer who is too big for any server (`too_big.json`)

`acme` has eight branches. Berlin alone is 30% of the company. One message in a hundred takes 30 ms longer.

| Parts | Largest part | Can do | One invoice: p50, p99 | One total: calls | p50, p95, p99 | Move to a branch on another server | Wrong totals while 100 invoices change branch |
|---|---|---|---|---|---|---|---|
| 1 | 100% | 1x | 3.7 ms, 33.8 ms | 1 | 6.7 ms, 10 ms, 35.7 ms | one commit | 0 of 75 |
| 2 | 51% | 2x | 3.7 ms, 33.8 ms | 2 | 7.5 ms, 10.8 ms, 36.7 ms | 409 `two_places` | 77 of 151 |
| 4 | 30% | 3.3x | 3.7 ms, 33.8 ms | 4 | 8.5 ms, 35.9 ms, 37.9 ms | 409 `two_places` | 58 of 116 |
| 8 | 30% | 3.3x | 3.7 ms, 33.8 ms | 8 | 9.2 ms, 37.1 ms, 39.1 ms | 409 `two_places` | 39 of 70 |

* **What stays simple:** everything in one branch. One invoice takes as long as before, with a real transaction.
* **Cutting has an end.** With four parts, berlin is alone, and eight parts can do no more than four. The next step would be to cut
  berlin, and then the invoice numbers of a branch are no longer in one place.
* **A total asks everybody**, and is as slow as the slowest. With one part, the one slow message in a hundred shows in the p99. From
  four parts on it shows in the p95.
* **A total can be wrong**, and this is the expensive part. While 100 invoices are moved from paris to berlin (a new one there, the
  old one cancelled here), the total should never change. With one part it never did. With two, half of the reads were wrong: a sum
  over two servers is not read at one moment. If that is not acceptable, compute totals from a log of changes, and say from which
  minute they are.

An invoice that changes to a branch on another server gets a 409 with an explanation. Two steps with a way back would be a
[saga](../../patterns/saga/). To pretend that it is one step would be worse than to refuse.

Given a customer with 20 cores, the planner makes two parts of 9.8 and 10.2 cores, on two XL servers.

**And read copies?** They are the other answer to "too big". Each copy has to do all writes:

| Read copies | Can do, with 5% writes | Can do, with 30% writes |
|---|---|---|
| 1 | 1x | 1x |
| 2 | 1.9x | 1.54x |
| 4 | 3.48x | 2.11x |
| 8 | 5.93x | 2.58x |

With 5% writes, copies help well. With 30%, eight copies do 2.58 times the work of one. And whatever needs all rows in one place,
like the size of the disk, does not get smaller at all. See [replication and read
replicas](../../databases/replication-read-replicas/).

### 9. A server dies (`spare_room.json`)

998 customers on shared servers. After the death of any one server, its customers have to fit on the others, and no server may be
above 90%. How many servers does that take?

| Room for copies | Servers | Money a month | Booked, mean | Customers without a place after one death | CPU of the fullest survivor |
|---|---|---|---|---|---|
| no copies | 11 | $4,070 | 85% | 117 | 90% |
| one partner per server | 22 | $8,140 | 43% | 0 | 88% |
| spread over all servers | 13 | $4,810 | 71% | 0 | 90% |

**Partners double everything.** Spreading costs two servers instead of eleven, because each dead server is shared out among all
others, and the same free space is promised to many. The fewer servers there are, the more expensive this is: with three, a third of
everything has to stay free.

And without keeping room? The customers are put somewhere anyway. All servers were at 70%:

| Servers, filled to 70% | Load of the others after one death | p50 | p99 | Failed |
|---|---|---|---|---|
| 2 | 140% | 2,000 ms | 2,000 ms | 77.9% |
| 3 | 105% | 2,000 ms | 2,000 ms | 69.7% |
| 4 | 93% | 151 ms | 1,126 ms | 0.1% |
| 6 | 84% | 107 ms | 455 ms | 0% |
| 11 | 77% | 97 ms | 371 ms | 0% |

With two or three servers, one death takes everybody down, also those who lived elsewhere. From six on it is hardly noticed. So a
fleet of six medium servers is safer than one of three large ones, with the same number of cores.

Own servers do not need a twin each. Two spare ones, in two zones, wait for whichever dies: $740 a month in all. For the two large
customers of the mix a twin each would cost the same. With one server for each customer the twins would double $130,640.

## Usage

In code, everything is one `Platform`. This is the whole story of a customer who outgrows a shared server, without HTTP and without
waiting, on the virtual clock ([Platform](src/platform.js), [VirtualClock](src/clock.js)):

```js
import { VirtualClock } from './src/clock.js';
import { Platform } from './src/platform.js';

const clock = new VirtualClock();
const p = new Platform({ timers: clock });
await clock.settle(async () => {
  for (const zone of ['a', 'b', 'c']) await p.startServer({ zone, kind: 'shared', size: 'L' });
  p.signUp('acme', { plan: 'enterprise', server: 's1', copy: 's2' });
  await p.addGateway();

  const need = { cpu: 3, memory: 6, disk: 80, connections: 60 }; // 38% of a shared server
  p.store.book({ acme: { need, gb: 80 } });
  console.log(p.plan());             // [] : one look is not enough
  const [proposal] = p.plan();       // acme needs 38% of a shared server, to a new server of its own
  console.log(await p.carryOut(proposal)); // { id: 1, outcome: 'done' }
  console.log(p.store.map.units.acme.server); // s4
});
```

In a running system `p.run()` does the rounds, and `p.round()` is one of them: measure, plan, carry out one move, close own servers
that nobody uses any more.

## Real-world examples

What these pages said when this lesson was written (December 2026):

* **AWS** describes [silo, pool and
  bridge](https://docs.aws.amazon.com/wellarchitected/latest/saas-lens/silo-pool-and-bridge-models.html) in its SaaS Lens. Even in a
  silo, sign-up, identity and operations are shared by all. A bridge can also mean that one service of a product is shared and
  another is not.
* **Azure** says about [tenancy
  models](https://learn.microsoft.com/en-us/azure/architecture/guide/multitenant/considerations/tenancy-models) that a hundred
  tenants with a deployment each cost about a hundred times as much as one, that a mixture lets you charge more for a place of one's
  own, and that you then have to keep track of who is where. Its page on the [noisy
  neighbour](https://learn.microsoft.com/en-us/azure/architecture/antipatterns/noisy-neighbor/noisy-neighbor) adds that many small
  tenants with their peak at the same time can be one, too, and recommends putting together those whose use differs. That is example 4.
* **Azure SQL elastic pools** let [many databases share
  resources](https://learn.microsoft.com/en-us/azure/azure-sql/database/elastic-pool-overview?view=azuresql-db) if they have a low
  average and rare peaks at different times. The size of a pool is estimated as the larger of two numbers: all databases at their
  average, or the ones that peak together at their peak.
* **Citus** wrote in the [guide for multi-tenant applications](https://docs.citusdata.com/en/v9.2/use_cases/multi_tenant.html) of
  version 9.2 that sizes of tenants often follow a Zipf distribution: a few are very large. It could [give one tenant a shard of
  their own](https://docs.citusdata.com/en/v7.0/admin_guide/cluster_management.html) and move that shard to its own node.
* **Shopify** runs [pods](https://shopify.engineering/a-pods-architecture-to-allow-shopify-to-scale): sets of shops with datastores
  of their own behind shared application servers. Its article on [balancing
  shards](https://shopify.engineering/mysql-database-shard-balancing-terabyte-scale) rejects the same number of shops on each shard,
  because shops differ too much. It uses measured load, tries plans in a simulation first, and moves shops online: copy, follow the
  log, a short cutover, change the routing table, verify, remove the old rows.
* **Facebook's Shard Manager**
  ([article](https://engineering.fb.com/2020/08/24/production-engineering/scaling-services-with-shard-manager/),
  [paper](https://research.facebook.com/file/245575980870853/Shard-Manager-A-Generic-Shard-Management-Framework-for-Geo-distributed-Applications.pdf))
  never breaks two kinds of rules: what a server has, for each metric, and how many moves may run at once. The rest are goals, like
  spreading copies over failure domains. It improves a plan step by step and does not look for the best one.
* **Google's Borg** ([paper](https://static.googleusercontent.com/media/research.google.com/en//pubs/archive/43438.pdf)) reports
  that filling the emptiest machine first leaves pieces too small for large jobs, and that filling the fullest first punishes jobs
  with bursts. The rule it ended with tries to leave few *stranded* resources, such as free CPU on a machine without free memory.
  Our server with 3% CPU and 70% of its connections is one.
* **PostgreSQL** documents [row security](https://www.postgresql.org/docs/18/ddl-rowsecurity.html): switched on without a policy, it
  shows nothing. Owners of a table are exempt unless it is forced on them, superusers always. Unique keys are checked across all
  rows, so an error can still tell that a value exists. Put the tenant into the key.

## Trade-offs

| Choice | Buys | Costs |
|---|---|---|
| Mixed instead of all shared | nobody large next to somebody small | 7% more money, and two kinds of places to run |
| Mixed instead of one server each | 22 times less money | a planner, a mover, a map, and neighbours |
| Filled to 70%, act at 85% | few moves; a customer may grow for some days first | 30% of what is paid for is not planned with |
| Percentile instead of peak | 13 servers instead of 18 | in a rare hour somebody waits |
| Room for one dead server | its customers have somewhere to go | 13 servers instead of 11 |
| Fair queue and cap | one flood hurts one customer | that customer is refused while they need you most |
| The planner proposes, the store decides | two planners, or a wrong one, cannot break a rule | every rule exists twice |
| Few good moves | 115 GB instead of 1,605 | a plan that is never perfect |
| Splitting along branches | no customer is too big | totals over all branches are slower and can be wrong for a moment |

## Back-of-the-envelope

* **Servers.** 26 cores on average for 1,000 customers. The 95th percentile plus 20% makes about 80 cores of it. At 70% of 8 cores,
  that is 15 servers, with a mean use of 21.7%. If that number is much higher at your place, somebody is waiting; if it is much
  lower, somebody is paying.
* **One server each.** $90 + $40 is the smallest there is. Times 1,000: $130,000 before anybody has sent a request.
* **A move.** 111 GB at 200 MB/s: 555 seconds, a bit more than nine minutes. Add the time for starting a server. **The limit must
  hold for a quarter of an hour, not for a second.**
* **A dead server.** n servers at 70%: the others get 70% x n / (n - 1). Three: 105%. Eleven: 77%.
* **The map.** 107 bytes for each customer. 100,000 customers: 10.75 MB in each router.
* **The history.** 336 hours x 6 numbers x 8 bytes: 16 KB for each customer, 1.6 GB for 100,000, without the branches. That does not
  belong into the memory of one process.

## Failure modes

| What happens | What the system does | Test |
|---|---|---|
| One customer sends ten times as much | The limit holds in the first minute, neighbours notice nothing, the planner gives them their own server | `the limit acts at once, the small ones notice nothing, it gets its own server, and nothing is lost` |
| The planner and the map store are down that night | Serving goes on, the limit holds, the first round in the morning helps | `the planner is down all night: the limit holds, everybody is served, and the first round in the morning helps` |
| The target server dies during the move | The move is called off, the customer stays, the next attempt works | `the target server dies during the move: the customer stays where they are, and the next attempt works` |
| Somebody fits on no server | Split along the branches, while they write | `and fits on none: it is split along its branches while it writes` |
| The old server dies after the switch | The new place serves; the old one is told when it is back | `the source dies after the switch: the new place serves, the old one is told later` |
| The old server dies before the switch | Nothing is thrown away. The customer waits until it is back | `the source dies before it: nobody goes back to it before it can be opened` |
| The map store is away at the switch | The customer waits behind the fence until it is back. The store can stop a customer in **two more cases, both in the second after a move**: they were split, or their old server was closed, and the router has no new map yet | `the map store is away at the switch: the customer waits until it is back` |
| A mover sleeps and wakes up too late | Its token is old, every server refuses it | `a mover that wakes up after somebody else has taken over does no harm, wherever it slept` |
| Somebody writes faster than we copy | The move is called off before the fence | `a customer who writes faster than we copy is not moved now` |
| The copy differs from the original | The move is called off, the original goes on | `a copy that is not the same is not used` |
| Two planners at once | The second one is refused as `stale` | `bug_two_planners_put_two_customers_into_the_same_gap` |
| A copy takes longer than the lease | The mover renews the lease while it copies, so nobody takes the move away from it | `bug_long_copy_taken_away_from_a_mover_that_is_alive` |
| A mover dies behind the fence, and many requests of that customer wait until their time is up | They end with a 504. A last try that had no time left does not count as a failure of the server, so its breaker stays closed for the neighbours | `bug_held_requests_open_the_breaker_for_the_neighbours` |
| A server dies while it works | 502 for a write that was on its way, 503 for its customers after that, nothing for others | `a server that is killed: 503 for its customers, nothing for the others, and nothing is lost` |
| A dead server is asked again and again | The breaker answers instead of it | `a dead server: 503 at once, then without even asking, and the neighbours of other servers notice nothing` |
| A router gets a broken map, or none | It keeps the last good one | `a bad map, or none, leaves the last good one` |
| The map store hangs | A request that needs it waits 200 ms, then goes on without it | `a map store that hangs holds a request for a moment only` |
| One part of a split customer is away | Its branches and all totals fail. Half a sum is not an answer | `one part that does not answer makes the total fail: half a sum is worse than none` |
| A query without the customer's filter | The database adds it | `bug_query_without_the_tenant_filter_shows_other_customers` |

## Security

**1. Customers are kept apart, four times.** Each of these would be enough on a good day.

* The *gateway* takes the customer from the signed login and from nowhere else.
* The *router* builds the call from what was checked. Of the client's headers only the `Idempotency-Key` and a well-formed request
  id go on.
* The *server* serves a call only if it is signed, for this server, not older than ten seconds and not after its deadline, and for
  a customer who lives here at this epoch.
* The *database* adds the filter to every read and checks the name on every row that is written.

The test `nobody reads or changes what belongs to somebody else, whatever they send` tries names in headers, bodies, queries and
paths. The property test looks for foreign rows after random moves, splits and crashes.

**2. Four keys for four doors.** Customers' logins, operators' logins, calls from routers, commands of the mover. A stolen router
key cannot start a move, and an operator's login reads no invoices. The keys come from `LOGIN_KEY`, `ADMIN_KEY`, `HOP_KEY` and
`CONTROL_KEY`; what is not given, or is empty, is random and ends with the process. Nothing is in the repository.

**3. What shared servers and moves leave behind.** On a shared server somebody can feel from the time of their own answers how busy
the others are. Whoever must not leak even that needs a server of their own. A move is a copy of somebody's books: copies that were
never opened are deleted by `sweep`, the old rows at the end of the move, and backups of the old server still have them.

**4. The operators.** A viewer reads, an operator changes, and every attempt to change something is written down, the refused ones
too. Reading is not, unless the login was wrong. The log has the last 1,000 entries, in memory. Attempts without a valid login may
be only 50 of them, or anybody who reaches the port could push out what an operator has done.

**What production needs beyond this.** TLS on every hop (here all is on loopback). Keys from a key service, two of each during a
change. Calls signed with a key for each server, so that one server that was broken into cannot sign for others. A number used
once in each call: here a recorded call can be sent again to the same server until its deadline, two seconds, and only the
idempotency key keeps a write from happening twice. An end for the idempotency keys: here they are kept as long as the customer.
Encryption with a key for each customer, which also makes "delete everything of theirs" one step. The admin port on an internal
network, and `/metrics` too, because it has the names of customers in it.

## Going deeper: running it at scale

![Scaling: money, servers and the slowest one percent for all shared, one server each and mixed, with the line between shared and own; gigabytes copied by a new plan against a few good moves, and the room for a dead server; the night in which the largest customer grows tenfold, minute by minute, for four ways to run the service; and the capacity plan at 1x, 10x and 100x](docs/scaling.png)

### 1. Scaling

* **Gateways and routers** keep nothing but the map, the buckets and the breakers. Add as many as you like. The limit is counted in
  each of them, so with four gateways a customer can send four times as much. Divide the rate, or use a [shared
  limit](../../rate-limiting/).
* **Servers** are added by the planner. Each has its own database, so there is no common one that could be full.
* **The planner** is one loop, and it may be slow. It looks at every customer in each round. A thousand are nothing, a hundred
  thousand should be cut into groups with a planner each.
* **The mover** copies one customer at a time. `maxMoves` is a budget, and it is a promise to the disks and the network that
  customers use as well.

### 2. Consistency

* **One customer, one place:** every read sees every write before it, also across a move. The epoch takes care of that.
* **A split customer:** the same within a branch. Over all branches, a list or a total is put together from several moments.
* **The map** in a router is up to a second old, and that never makes an answer wrong, only slower.
* **What is booked** in the map is as old as the last round: three minutes in `make run`, and longer while a move is carried out,
  because the round waits for it. Between two rounds customers grow and nobody knows. That is what the space between 70% and 100%
  is for.

### 3. Failure handling

* **What is shared by all:** the gateways' code, the map store, the keys, and every release. Placement does not protect from a bad
  release; [cells](../cell-based-architecture/#releases-cell-by-cell) do.
* **A dead shared server** hits up to 186 customers here, and they are down until it is back, because this lesson keeps room and no
  second copy of the rows. With [replicas](../../databases/replication-read-replicas/), the map already names the place where the
  replica belongs, and taking over is a switch without a copy.
* **Never plan with a hole in the numbers.** If the meter has nothing for a customer, the last booked size stays. A day of history
  is needed before anything is booked smaller.

### 4. Observability

Every request is one JSON line with request id, customer, server, status, reason and time. `GET /metrics` has:

| Metric | What to look at |
|---|---|
| `server_booked_share{server,kind,resource}` | above 0.85 the planner should act. The label says **which** resource is full |
| `tenant_booked_cores{tenant,unit,server}` | who is large, and who becomes it |
| `gateway_requests_total{server,status,reason}` | `rate_limit` and `tenant_busy`: somebody is held back |
| `gateway_request_seconds` | the usual percentiles |
| `server_waiting{server}`, `server_refused_total{server,reason}` | `server_busy` is an alarm: everybody on it is refused |
| `moves{state}` | anything but `done` and `called_off` for longer than a move takes |
| `planner_problems` | above 0: a person has to look |
| `placement_map_version` against `router_map_version{router}` | a router that no longer gets the map |
| `router_events_total{event}` | `redirects` follow moves. `mapsRefused` should be 0 for ever |
| `server_up{server}` | down |

Requests are counted for each server and not for each customer. A thousand customers, a dozen servers and ten reasons would be
120,000 series. Who sent what is in the logs and in the meter.

### 5. Load test

`make load-test` has two parts. **The first is a model**: the thousand customers for a day, a minute of each hour request by request
(432,524 in all). From nine o'clock on, six of them have four times as much to do.

| Model | Planner | Servers, morning and night | Money a month | Small: p50, p95, p99 | Medium: p50, p95, p99 | Large: p50, p95, p99 | Failed, large | Fullest server-hour | Moves | GB |
|---|---|---|---|---|---|---|---|---|---|---|
| all shared | off | 15, 15 | $5,550 | 84, 238, 332 ms | 85, 239, 334 ms | 88, 250, 356 ms | 0% | 83% | 0 | 0 |
| all shared | on | 15, 18 | $6,660 | 84, 238, 332 ms | 85, 238, 334 ms | 88, 248, 350 ms | 0% | 78% | 6 | 91 |
| one server each | off | 1,000, 1,000 | $130,640 | 84, 238, 332 ms | 96, 429, 1,872 ms | 111, 2,000, 2,000 ms | 18.4% | 233% | 0 | 0 |
| one server each | on | 1,000, 1,000 | $131,120 | 84, 238, 332 ms | 89, 258, 386 ms | 89, 278, 1,963 ms | 1.6% | 153% | 4 | 81 |
| mixed | off | 16, 16 | $5,920 | 84, 238, 332 ms | 85, 240, 335 ms | 88, 252, 366 ms | 0% | 87% | 0 | 0 |
| mixed | on | 16, 20 | $6,920 | 84, 238, 332 ms | 85, 239, 333 ms | 86, 242, 338 ms | 0% | 71% | 7 | 134 |

* **All shared** gets through the day. Somebody who grows borrows from a hundred others who do not.
* **One server each** is the worst place for somebody who grows. Their server has two cores and no neighbours to borrow from: 18.4%
  of the requests of the large ones fail. The planner brings that to 1.6%, and it can only act after the hour in which it happened.
* **Mixed** has the best numbers for the large ones, 338 ms at p99, for 5% of the price of one server each.

**Then the night.** The largest customer grows tenfold in minute 5: from 15 requests a second to 154. The table shows each phase,
for the customers next to them and for themselves.

| Model | Phase | Small: p50, p99 | failed | The one that grew: p50, p99 | failed |
|---|---|---|---|---|---|
| all shared, no protection | before | 84 ms, 338 ms | 0% | 84 ms, 337 ms | 0% |
|  | flooded | 2,000 ms, 2,000 ms | 99.8% | 2,000 ms, 2,000 ms | 99.9% |
| all shared, limit and fair queue | before | 84 ms, 338 ms | 0% | 84 ms, 337 ms | 0% |
|  | until the limit acts | 66 ms, 294 ms | 0% | 653 ms, 861 ms | 45.4% |
|  | limited | 81 ms, 332 ms | 0% | 454 ms, 897 ms | 61.3% |
| the same, and may get an own server | before | 84 ms, 338 ms | 0% | 84 ms, 337 ms | 0% |
|  | until the limit acts | 66 ms, 294 ms | 0% | 653 ms, 861 ms | 45.4% |
|  | limited | 81 ms, 327 ms | 0% | 435 ms, 899 ms | 61.5% |
|  | copying | 81 ms, 353 ms | 0% | 445 ms, 890 ms | 60.9% |
|  | after | 82 ms, 332 ms | 0% | 84 ms, 332 ms | 0% |
| mixed | before | 85 ms, 347 ms | 0% | 84 ms, 337 ms | 0% |
|  | flooded | 84 ms, 329 ms | 0% | 578 ms, 846 ms | 48.2% |
|  | copying | 84 ms, 335 ms | 0% | 648 ms, 921 ms | 53.8% |
|  | after | 84 ms, 326 ms | 0% | 84 ms, 332 ms | 0% |
| one server each | before | 84 ms, 334 ms | 0% | 84 ms, 337 ms | 0% |
|  | flooded | 83 ms, 338 ms | 0% | 578 ms, 846 ms | 48.2% |
|  | copying | 84 ms, 335 ms | 0% | 648 ms, 921 ms | 53.8% |
|  | after | 85 ms, 328 ms | 0% | 84 ms, 332 ms | 0% |

In the third model the line is at 60%, and on an ordinary day this customer needs 58% of a shared server. The limit acts after three
seconds, the planner after two minutes, the copy begins in minute 11, and the switch is in minute 20.

* **Before the limit acts**, the bucket gives out its burst of 240 requests. The queue behind it holds already: 45% of the large
  customer's requests are refused by the cap, and the neighbours are not slower than on any other evening.
* **While the limit holds** the neighbours have 0% errors, and the large customer has 61.5%. A limit is not a solution. In the
  second block it stays like this until somebody wakes up.
* **The planner** needs two rounds, a server needs four minutes to start, 111 GB need nine. That is most of the 15 minutes. Two
  things would make it shorter: a warm spare server, and a customer who has their own place *before* the night. The line in example
  2 decides that, too.
* **During the copy** the neighbours' p99 goes from 327 to 353 ms. **After the switch** nobody is refused, on two servers with 16
  cores each.
* **Without protection**, everybody on the server is down after less than a minute, and stays down.
* **One server each** is no better in this night than the mix. The own server is too small for ten times the load, whoever pays for
  it.

**The second part is real**: gateway, router and four servers on loopback ports, 12 customers and 24 clients. A busy customer is
moved twice, and one server is killed and started again. The run fails if anything is lost, doubled, or shown to somebody else, or
if anybody is refused who does not live on the dead server. From one run:

```text
requests of 12 customers, 24 clients                 6,027
invoices acknowledged                                2,313
lost, doubled, changed                               0, 0, 0
rows of somebody else                                0
customers with no owner or two                       0
moves of a customer who was writing                  2
requests that the old server sent on                 3
answers by status                                    200: 2310, 201: 2313, 502: 4, 503: 1400
writes sent again with their key                     1401
speed on this machine (not checked)                  1678 requests/s, p50 13.9 ms, p99 30.1 ms
PASS
```

The 503s are the clients of the dead server, who ask again every millisecond with the same key until it is back. The 502s are
requests that were on their way when it died. They were sent again, and no invoice exists twice.

### 6. Capacity planning

|  | 1x | 10x | 100x |
|---|---|---|---|
| Customers | 1,000 | 10,000 | 100,000 |
| Requests/s at the peak | 650 | 6,500 | 65,000 |
| Gateways | 2 | 4 | 33 |
| Shared servers, own servers | 14, 2 | 140, 20 | 1,400, 200 |
| Money a month, mixed | $5,920 | $59,200 | $592,000 |
| Money a month, one server each | $130,640 | $1,306,400 | $13,064,000 |
| Router map, MB | 0.11 | 1.07 | 10.75 |
| The map to all gateways every 10 s, Mbit/s | 0.2 | 3.4 | 283.7 |
| GB moved a day | 134 | 1,340 | 13,400 |
| Hours of copying a day | 0.2 | 1.9 | 18.6 |
| Connections per server from the gateways | 20 | 40 | 330 |
| Tables per server with a schema each | 1,429 | 1,429 | 1,429 |
| The same in all | 20,000 | 200,000 | 2,000,000 |

Assumed: 22,464 requests a day for each customer, 2.5 times the mean at the peak, 2,000 requests a second for each gateway, 20
tables, 10 connections from a gateway to a server, and the GB that the simulated day has moved. See
[capacity.js](src/sim/capacity.js).

#### What changes at 10x and 100x

**10x** (10,000 customers). More servers and two more gateways; the design stays. One move at a time is still enough: two hours of
copying a day. Now a schema for each customer hurts: 200,000 tables have to be changed for one new column. The meter's history moves
out of the process into a database for time series. Several people look at the planner, so its rules need an owner.

**100x** (100,000 customers). Three things break. The copying of one mover fills 18.6 hours of the day: allow several moves at once,
in different zones, never two on one server. The map has 10.75 MB, and sending all of it to 33 gateways every ten seconds is 284
Mbit/s: send the changes, or only the customers a gateway serves. And 330 connections from gateways to each server are two fifths of
what an L has: put a [connection pool](../connection-pooling/) in between. The better answer is to stop growing this one system. Cut
it into [cells](../cell-based-architecture/) of 1,000 to 10,000 customers, each with its own map, planner and mover.

**Limits to know before you reach them**

| What | Here | What comes then |
|---|---|---|
| the largest server | XL, 16 cores, filled to 70%: 11.2 cores for one customer | parts, along the branches |
| the largest branch | the same 11.2 cores | a person: `planner_problems`. A second split key was needed from the first day |
| connections of an L server | 800; ten from each gateway: 80 gateways, with nothing left for anybody else | a pool in between |
| the map | 107 bytes for each customer, checked and replaced as a whole | cells, or a map by parts |
| schemas | 20 tables for each customer: 1,429 on each server, every one with its own migration | shared tables |
| new customers | a router learns of them after a second, or by asking once | nothing to do |

## Running it in production

**Measure for each customer:** the four resources by hour, requests refused, the p99 of their answers, the GB, the busiest branch,
and the share of the server they live on. Look at the *ten that grew most this week*. The list of the ten largest never changes and
tells you nothing.

**Alerts, and who they wake up**

| Alert | When | Wakes somebody up? |
|---|---|---|
| Everybody on a server is refused | `server_busy` above 0 for a minute | yes |
| A server is down | `server_up` is 0 for a minute | yes |
| A customer is held back | more than 5% `rate_limit` for 15 minutes, for a customer on a large plan | yes, and tell the customer first |
| A move is stuck | `switching` for more than a minute, `copying` for more than two hours | the first one: yes |
| The planner cannot help | `planner_problems` above 0 for two rounds | in the morning |
| A server is above 85% | for a day | in the morning: the planner should have acted |
| A router has an old map | more than 60 seconds behind | in the morning. Requests still find their way |

**Runbook: one customer is growing fast**

1. Is anybody else hurt? Look at `server_waiting` and `server_refused_total` of their server. If the cap holds, there is time.
2. Who is it, and what do they do? `GET /admin/usage/acme` shows what is booked, the last minutes and the branches. A script that
   has gone wild is a phone call and not a move.
3. What would the planner do? `GET /admin/plan` answers without doing it.
4. Let it: `POST /admin/plan`, twice if the first round was not the second in a row that sees the problem. Or decide by yourself:
   `POST /admin/moves` with `{"unit":"acme","to":"s3","copy":"s1"}`. Then look at `booked` in `GET /admin/placement` first: a move
   by hand may fill a server above 70%, and the planner will empty it again above 85%.
5. Until the move is done they are limited. Tell them so, with a time. For a good customer, raise the limit only as far as the
   server has room: the neighbours come first.
6. If the planner makes it worse, switch it off: `POST /admin/planner/off`. Serving does not need it. Then look for the reason in
   the numbers of the meter, not in the planner. It is nearly always a wrong size.
7. Afterwards: should they have had their own server before? If yes, move the line.

**Rolling out a new plan.** A new percentile or a new line changes the size of *everybody* at once, and the planner would like to
move half of them. So first compute the new plan and count its moves and GB, without carrying anything out. Then change the rule for
the customers of one server. Then let the planner go, with `maxMoves` 1 and a budget of GB for each night. Keep the old rule in the
release for a week. Because every plan is carried out in single moves and each of them leaves a correct map, you can stop after any
of them.

**Telling customers about a move.** For a pause of some milliseconds nobody needs a letter. They do need one if something changes
that they can see or have signed: the country in which the data is, an address that is on the list of their firewall, the price. Do
not promise "no interruption"; promise what happens to a request in the pause: it waits, or it can be sent again with the same key.
Ask large customers for hours in which you should not move them, and give those to the planner as a rule.

**Bills that match the cost.** On an own server the customer costs the server. On a shared one, share the price by the *booked* part
of the fullest resource, and not by requests. Somebody who sends little and holds 150 connections fills the server as much as
somebody who computes all day. [models.js](src/sim/models.js) does it in this way, and the shares add up to exactly what is paid. Do
not pass that number on to customers: it changes when a neighbour leaves. Use it to see which *plan* loses money. And give the own
server a price of its own. It is the one thing in this lesson that customers ask for by name.

## API

Customers and operators use `Authorization: Bearer <login>`, with different logins and different ports. The samples come from the
running server.

| Door | Request | What it does |
|---|---|---|
| shop | `POST /invoices` `{"branch","customer","cents"}` | a new invoice. An `Idempotency-Key` makes a repeat harmless |
| shop | `GET /invoices/{id}`, `GET /invoices?branch=&limit=` | one; the newest, of one branch or of all |
| shop | `POST /invoices/{id}/move` `{"branch"}`, `POST /invoices/{id}/cancel` | to another branch, in one commit; cancelled |
| shop | `GET /totals`, `GET /reports/largest` | number and sum of open invoices; the ten largest open ones |
| shop | `GET /health`, `GET /metrics` | without a login. `/metrics` belongs on an internal network |
| admin, viewer | `GET /admin/placement`, `/admin/usage/{customer}`, `/admin/moves`, `/admin/plan`, `/admin/audit` | who is where; what somebody uses; the journal; what the planner would do; who tried what |
| admin, operator | `POST /admin/plan` | one round: measure, plan, carry out the first move |
| admin, operator | `POST /admin/moves` `{"unit","to","copy"}` | one move by hand. The store checks it like any other: room up to 100%. The 70% of the planner is not asked |
| admin, operator | `POST /admin/planner/on`, `/admin/planner/off` | the emergency stop |
| lab | `POST /admin/servers/{id}/kill`, `/restart` | breaks a server and repairs it |

```text
POST /invoices   Idempotency-Key: order-77   {"branch":"berlin","customer":"Mia","cents":4200}      (acme)
201   {"id":"berlin-1","branch":"berlin","customer":"Mia","cents":4200,"state":"open","at":1798340112956}

GET /totals      X-Tenant: acme                                                                     (bolt)
200   {"invoices":0,"cents":0}

POST /admin/moves   {"unit":"acme","to":"s3","copy":"s2"}                                           (oscar, operator)
200   {"id":1,"outcome":"done"}

GET /admin/usage/acme                                                                               (vera, viewer)
200   {"tenant":"acme","plan":"enterprise","units":[{"unit":"acme","server":"s3","booked":{"cpu":2,"memory":4,
       "disk":40,"connections":40},"recentCores":0,"branches":{"berlin":1}}]}

POST /admin/planner/off                                                                             (vera, viewer)
403   {"error":"role","message":"this needs the role operator, vera is viewer"}

GET /totals      (acme, after s3 was killed)
503   Retry-After: 1
      {"error":"server_down","message":"your server is down, we are on it"}
```

Status codes for customers: 400 bad request; 401 `login`, `login_expired`; 404 no such page, invoice or customer; 409 `not_open`,
`two_places`; 408 the body did not arrive in two seconds; 413 body above 16 KB; 422 the key was used for something else (of a
split customer, for a branch in the same part); 429 `rate_limit` (the plan), `tenant_busy` (too many waiting); 502 the connection
broke, nobody knows; 503 `server_down`, `server_busy`, `moving`; 504 no answer in time. With 429 and 503 comes a `Retry-After`.
After a 502 or 504, send a write again with the same `Idempotency-Key`.

## How to run

Node.js 22. No `npm install`: there are no dependencies. From this folder:

```bash
make test        # unit, integration (real HTTP on free ports) and regression tests
make examples    # every worked example, with its checks
make run         # the service on 127.0.0.1:18158 (Ctrl-C stops it)
make run-all     # the examples, then a smoke check against the server on 127.0.0.1:18158
make load-test   # the simulated day and night, then a short real HTTP run
make golden      # regenerate tests/regression/golden/*.json after an intended change
make coverage    # line coverage with c8 (fetched by npx)
```

With `make run` in another terminal:

```bash
. .run/env           # SHOP, ADMIN; ACME, BOLT; VIEWER, OPERATOR
shop() { curl -s -H "Authorization: Bearer $1" "${@:3}" "$SHOP$2"; echo; }
admin() { curl -s -H "Authorization: Bearer $1" "${@:3}" "$ADMIN/admin/$2"; echo; }

shop $ACME /invoices -H 'Idempotency-Key: a1' -d '{"branch":"berlin","customer":"Mia","cents":4200}'
shop $ACME /invoices -H 'Idempotency-Key: a1' -d '{"branch":"berlin","customer":"Mia","cents":4200}'   # the same invoice
shop $BOLT /totals -H 'X-Tenant: acme'                       # nothing of acme

admin $VIEWER placement                                      # who is where
admin $OPERATOR moves -d '{"unit":"acme","to":"s3","copy":"s2"}'
shop $ACME /totals                                           # still there, from another server
curl -s $SHOP/metrics | grep -E '^(moves|router_events_total)'

admin $OPERATOR servers/s3/kill -X POST
shop $ACME /totals                                           # server_down
shop $BOLT /totals                                           # has not noticed anything
admin $OPERATOR servers/s3/restart -X POST
sleep 1; shop $ACME /totals                                  # the invoice is still there
admin $VIEWER audit
```

`.run/env` holds logins that end after an hour. It can be read only by you, and is worth nothing once the process has ended,
unless you gave the keys yourself.

## Tests

`make test` runs 332 tests. Nothing in them depends on how fast the machine is: plans, moves and meters go forward in explicit
steps or on the virtual clock, and tests over real HTTP wait for a state and not for a time.

* **Unit** ([tests/unit](tests/unit/), 217): each part with its edges. The packing rules against the lower bound, and the
  exhaustive search against a slower one that cuts nothing off. Every field of a signed call, changed one by one. Every way in
  which a router can be refused.
* **Integration** ([tests/integration](tests/integration/), 19): the whole service over HTTP. `failure.test.js` is the night of
  the tenfold growth with its three accidents. `property.test.js` plays 40 random histories: customers come, grow, leave and are
  split, movers die after any step, servers die, and two planners plan at the same time. After each step everybody has at most one
  owner that accepts writes, no plan has put a server above what it has, and copies are in other zones. At the end no acknowledged
  write is lost or doubled, and the planner has nothing left to do.
* **Regression** ([tests/regression](tests/regression/), 96): every example against its golden file, what this page says, its
  tables and the names of its tests, and named bugs: `bug_query_without_the_tenant_filter_shows_other_customers`,
  `bug_tenant_taken_from_a_header`, `bug_idempotency_key_of_one_customer_answers_another`,
  `bug_owner_checked_before_the_queue_and_not_in_the_commit`, `bug_idempotency_keys_left_behind_so_a_repeat_is_doubled`,
  `bug_broken_write_sent_again_by_the_router`, `bug_reads_served_behind_the_fence`,
  `bug_two_planners_put_two_customers_into_the_same_gap`, `bug_dead_target_blocks_the_customer_for_ever`,
  `bug_total_of_one_part_after_a_split`, `bug_move_to_a_branch_on_another_server_written_to_the_wrong_part`,
  `bug_limited_customer_looks_small_and_is_never_moved`, `bug_growth_of_one_night_hidden_in_two_weeks_of_history`,
  `bug_customer_with_no_history_booked_as_nothing`, `bug_idle_customer_saves_up_turns_and_then_starves_the_others`,
  `bug_new_customer_is_unknown_because_somebody_else_had_just_asked_for_the_map`,
  `bug_customer_called_constructor_finds_something_in_the_map`, `bug_branch_in_a_list_overwrites_the_first_invoice`,
  `bug_empty_variable_is_a_key_that_everybody_knows`, `bug_unit_in_a_list_opens_a_move_that_never_ends`,
  `bug_long_copy_taken_away_from_a_mover_that_is_alive`,
  `bug_pause_grows_with_the_rows_because_they_are_counted_behind_the_fence`,
  `bug_held_requests_open_the_breaker_for_the_neighbours`, `bug_one_bad_minute_seen_twice_moves_a_customer`,
  `bug_property_test_without_teeth`.

A property test can be blind. `bug_property_test_without_teeth` takes the fence away, and then the check of the owner in the commit,
and expects histories to fail.

## Common mistakes

* **Taking the customer from a header or a path.** It works in every demonstration.
* **Leaving the tenant's filter to the queries.** There will be a thousand of them, written by thirty people.
* **Logging in to the database as the owner of the tables.** Row level security is then switched on and does nothing.
* **Looking at the CPU only.** The server that is full is the one whose graph looks fine.
* **Not counting refused requests.** The limit hides the growth from the planner.
* **Checking who lives here before the queue, and not in the commit.** Between the two, somebody can be moved.
* **Forgetting the idempotency keys in a move.** Rows arrive complete, and the first repeat makes a second invoice.
* **Putting off the second key.** A customer who has outgrown the largest server is the worst moment to find out that nothing in the
  data says how to cut them.

## Further reading

The pages under [Real-world examples](#real-world-examples), and in this repo: [cell-based
architecture](../cell-based-architecture/) (the move in full depth, and where to go at 100x), [partitioning and
rebalancing](../partitioning-rebalancing/) (the same problem for key ranges), [sharding](../../sharding/) (directories and hot
keys), [bulkhead](../../patterns/bulkhead/) (caps, and shuffle shards as a third way between shared and own), [control plane and
data plane](../control-plane-data-plane/) (how to bring the map to the routers when the store is away), [replication and read
replicas](../../databases/replication-read-replicas/) (the copy that is only a free place here), [load shedding](../load-shedding/)
(whom to refuse when a whole server is too busy), and [latency percentiles and capacity
planning](../latency-percentiles-capacity-planning/) (why the p99 of a total is worse than that of its parts).

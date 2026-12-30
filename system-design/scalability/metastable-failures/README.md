# Metastable failures (Python)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/python--system-design-scalability-metastable-failures.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/python.yml)

Author: Animesh Kumar Dubey

It is ten in the morning, and an online shop restarts its price servers one after the other, as it does every week. For a few
seconds there are fewer servers and a colder cache. Then all servers are back. Nothing is broken any more. The network is fine, the
database is fine, no code has changed. And the shop is down. The processors run at 100%, the database is as busy as it can be, and
no customer gets a page. It is still like that at eleven, at noon, and at midnight.

Some outages end when their cause ends. This kind does not, because the system now keeps *itself* overloaded. Everybody has heard
of one of the reasons: clients ask again when they get no answer, so a slow service gets more work. There are others. This lesson
builds a small shop with three of them, measures each alone and all together, predicts at which load the danger begins, and then
practises the way out, in the right order and in several wrong ones.

A few words are used on this whole page, and each means one thing:

| Word | Meaning here |
|---|---|
| **trigger** | what starts it: a restart, a flushed cache, ten slow seconds. It goes away again |
| **loop** | what keeps it going after that: trouble makes more work, and more work makes trouble |
| **healthy** | pages come out, and after any trigger they will come out again |
| **fragile** | pages come out just as well, but one trigger is enough and they stop for good |
| **stuck** | the trigger has gone, the price servers or the database are busy (one of the two at 70% or more of what it can do), and hardly any page comes out |
| **advertised capacity** | how many pages a second the shop serves while nothing is wrong. The number on the slide |
| **hidden capacity** | the load below which it *always* comes back by itself. No usual dashboard shows it |

In the literature the fragile and the stuck state are called *vulnerable* and *metastable*.

It uses ideas from other lessons and does not teach them again: [API gateway](../../patterns/api-gateway/) (the front door), [rate
limiting](../../rate-limiting/), [back-pressure](../../messaging/back-pressure/) (telling the one in front to slow down) and
[graceful degradation](../graceful-degradation/) (staying useful with less).

**How this differs from its neighbours.**

* [Retry with backoff](../../patterns/retry-backoff/) builds a good retry client and shows in one example how retries keep a server
  down. Here that is loop one of three, and the question is where it begins, what else has the same effect, and how to get out.
* [Load shedding](../load-shedding/) decides whom to refuse when there is too much to do. Here the refusing is one lever in a
  sequence. The load of a stuck shop is *not* too high: the same shop served the same people ten minutes ago.
* [Cache stampede protection](../../caching-layers/stampede-protection/) stops many callers from loading one entry at once. Here
  the whole cache goes cold and stays cold, and loading each entry once does not help as long as every row arrives too late.
* [Circuit breaker](../../patterns/circuit-breaker/) protects a caller from a service that is down. Example 7 measures which loops
  a breaker breaks: two or four of the five cases, depending on its settings.

**What is real and what is simulated.** Real code: the gateway with logins and limits, the shop with its retries, budget and
breaker, the price service with its line, workers and cache, the database with its hard limit, the signed calls, the guard, its
notebook and the operators' door. In the running service they talk HTTP over loopback ports. Simulated: all of them live in one
process. A price "costs" 40 ms because a worker is held for 40 ms, not because anything is computed. The tables are in memory.
Customers are invented: they come at random, look at popular products more often, wait three seconds, and some press reload.
Examples 1 to 10 and the day run the real classes on a virtual clock with function calls between them. Over HTTP run the failure
tests ([test_drill.py](tests/integration/test_drill.py), a smaller version of example 9), the service tests and the second part of
the load test. Load, costs and limits are chosen, not measured on anybody's system.

![Metastable failures: customers go through an API gateway with a signed login and limits to the shop service, which asks the price service through a breaker; the price service has a cache and its own database; three red loops show retries between price and shop, a cache that stays cold because its rows come too late, and customers who press reload because their page was ready after they had left; below, a guard reads the counters of all services once a second, asks a judge what they mean, gives its orders (a limit at the door, retries off, empty the lines, warm the cache) and writes each step into a notebook; a second guard stands by; operators use an admin API, which begins the recovery or gives the same orders by hand; at the bottom, joined by a dashed line, the same page is followed in the healthy shop, during the trigger and in the stuck shop](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`scalability_metastable_failures.py`](../../tools/diagrams/scalability_metastable_failures.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [inside the services](docs/lld.svg), [scaling](docs/scaling.svg), [deployment](docs/deployment.svg)). Every measured number in the images is read from the golden files.*

## The problem

1. **The cause is gone and it is still down.** Everybody looks for the cause. There is nothing to find, and every minute of looking
   is a minute of outage.
2. **All dashboards lie in the same way.** Before: errors 0%, processors at 52%, answers fast. The shop in example 8 looks like
   that in the very hour in which one stop of three seconds would keep it down.
3. **What helps on good days hurts on bad ones.** Retries hide small faults, and a cache makes the shop five times as large. Both
   also decide how deep it falls.
4. **The first reflex is wrong.** Restarting everything, adding servers and flushing the cache leave the shop exactly where it is,
   or make it worse. Example 9 measures it.
5. **Emptying the lines is not enough, and neither is refusing people.** Whoever opens the door too early is back at the start.

## When to use it, and when not to

Think about hidden capacity when:

* somebody waits for the answer and goes away, or asks again, when it takes too long;
* there are retries in more than one place, and nobody has multiplied them;
* a cache answers most questions, and the database behind it could not answer all of them;
* the service runs near what it can do, because that is cheap.

Do not bother, or not yet, when:

* **the load is always far below the hidden capacity.** Take your peak, multiply it by all attempts that a failing request can
  make in all layers, and by the reloads of the people. Then ask two things: could the workers do that many, and could the
  database answer that many with an empty cache? If both could, there is no loop. Write the number down and read on when it has
  changed;
* **nobody waits.** Batch work with no deadline is late after an outage, and never useless. A line of it drains. Loop three does
  not exist, and a retry does no harm as long as each job is done once;
* **one process and one user.** Restarting is then a good answer;
* you have no short lines and no deadlines yet. Build these two first (example 7). They cost next to nothing, and with them you may
  never need the guard of this lesson.

### Requirements

Functional: customers see a product page with their own price, and buy. Operators see how close the shop is to the danger, begin a
recovery with one button, or do each step by hand. A guard recognises the stuck state and carries out the recovery alone, if it has
been told that it may.

Non-functional (all checked in this lesson):

| Requirement | Target | Where |
|---|---|---|
| a page request ends | exactly once, with a page or one named reason | the property test, `test_the_drill`, the real run |
| hidden capacity on paper | within 13% of the measured one, for each loop and each combination, with or without a retry budget (15% with a pause of up to a second, where the formula takes the average pause). The circuit breaker is not in the formula | examples 2 to 5 |
| recovery after a trigger, with every fix | within 60 s, whatever happened | `test_with_every_fix_it_always_comes_back` |
| queries at a time | never more than the limit of the database | the property test |
| retries | never more than the budget | the property test, the real run |
| the guard in the way of a request | never. If it is dead, serving goes on with the last limits | `test_a_guard_that_dies_leaves_its_last_limit_and_nobody_waits_for_it` |
| recoveries begun without need | none in a peak, with a slow database, or while a line drains within 20 s. A line that needs longer counts as stuck, because waiting for it costs more pages | example 10 |
| what customers send about attempts or time | ignored | `test_a_client_cannot_give_itself_more_time_or_more_attempts` |

## Architecture

```mermaid
flowchart LR
    C[Customers<br/>wait 3 s, then reload] -->|signed login| G[API gateway<br/>login, limit per customer, room,<br/>limit of the guard, deadline]
    subgraph SERVING["serving: the way of every request"]
        G -->|signed call| S[Shop service<br/>line, 4 workers,<br/>retries, budget]
        S --> B[Circuit breaker] -->|signed call| P[Price service<br/>line, 4 workers]
        P --> K[(Price cache<br/>30 s)]
        P -->|miss| D[(Price database<br/>5 queries at a time)]
    end
    P -. "loop 1: no answer in 1 s, ask again" .-> S
    D -. "loop 2: the row comes too late, the cache stays cold" .-> K
    G -. "loop 3: the page is ready after they left" .-> C
    subgraph WATCHING["watching: no request waits for this"]
        W[Guard 1<br/>and guard 2 in reserve] <-->|how is the shop?| J[Judge<br/>hidden capacity, state]
        W <--> N[(Notebook<br/>lease, term, step)]
        A[Admin API<br/>roles, audit] -->|recover| W
    end
    G & S & P -->|counters, read once a second| W
    W & A ==>|limit at the door| G
    W & A ==>|retries off, empty| S
    W & A ==>|empty, warm| P
    O[Operators] -->|own login| A
```

### Where things are

| File | What it holds |
|---|---|
| [settings.py](metastable/settings.py) | the numbers and switches of the shop: as usually built, with the usual fixes, with every fix. Those of the recovery are in `Plan` in guard.py |
| [loop.py](metastable/loop.py), [station.py](metastable/station.py) | time and order; workers with a waiting line and its rules |
| [gateway.py](metastable/gateway.py), [keys.py](metastable/keys.py) | the front door and its limits; four keys, logins and signatures |
| [shop_service.py](metastable/shop_service.py), [breaker.py](metastable/breaker.py) | pages, attempts, retries; retry budget and circuit breaker |
| [price_service.py](metastable/price_service.py), [cache.py](metastable/cache.py), [database.py](metastable/database.py) | prices, fetches, warming; the cache; a database with a hard limit |
| [shop.py](metastable/shop.py) | all services in one process, wired with function calls: what the simulations drive |
| [formulas.py](metastable/formulas.py) | both capacities, the line after a shock, and the prediction for one shock |
| [watching.py](metastable/watching.py), [guard.py](metastable/guard.py) | from counters to a state; the steps of the recovery |
| [store.py](metastable/store.py), [levers.py](metastable/levers.py) | who is in charge and at which step; what the guard can move, and who may |
| [metrics.py](metastable/metrics.py) | the text of `GET /metrics` |
| [doors.py](metastable/doors.py), [admin.py](metastable/admin.py), [live.py](metastable/live.py), [server.py](metastable/server.py) | what each service answers; the operators; HTTP; `make run` |
| [sim](metastable/sim/) | the customers, the shocks, and every experiment of this page |
| [scenarios.py](metastable/scenarios.py), [tables.py](metastable/tables.py), [demo.py](metastable/demo.py), [loadtest.py](metastable/loadtest.py) | names, tables and claims of the examples; the load test |

## How it works

![Inside the services: the classes of the gateway, the shop service and the price service with their files, functions and fields; gray numbers 1 to 18 follow one page from the customer to the database; below, green letters a to h follow one round of the guard through the calls to the services, the notebook, the judge and the formulas; the operators' door calls the services, the guard and the notebook; the steps of the recovery from cut to idle; and all calls in words](docs/lld.png)

This is the code from the inside, with the names it really has. The gray numbers follow one page: door, limits, line, attempt,
line again, cache, query. An answer goes back through the `reply` that came with each call. The green letters follow the guard,
which looks once a second and shares nothing with a page but the doors of the services. The operators' door stands beside it: it
takes a new term from the notebook and gives its orders to the services itself. Purple is data that a part keeps or hands over.

![Algorithms: three timelines show the load, the work and the useful pages for each loop after a short trigger; four maps show load against the size of the shock, with a black line where the formula begins to say stuck and an X where it had said something else than what was measured; a table follows the recovery step by step, and two more compare eight other ways out and how fast people may come back](docs/algorithms.png)

### One shop, two capacities

The shop is small enough to calculate. Four price workers need 40 ms for a price: 100 prices a second. The database runs five
queries at a time and needs 200 ms for each: 25 queries a second. A price stays in the cache for 30 seconds, and at 60 pages a
second the cache answers 81% of the questions. One page needs one price.

```text
Cp = 4 / 0.040 s = 100 prices a second        h = share of the questions that the cache answers
Cd = 5 / 0.200 s =  25 queries a second       a = attempts that a failing visit really makes: attempts x pages

advertised capacity = min(Cp, Cd / (1 - h))
hidden capacity     = min(Cp / a, Cd / a)     as long as nothing on the way breaks a loop
```

The first line describes a good day: one attempt for each page, and only the misses reach the database. The second one describes
the worst day: every attempt fails, so all of them are made, and the cache is empty, so all of them reach the database. **If the
shop could carry even that, it comes back from anything.** Above it, it comes back only if the trigger was small enough. Just
below it, it comes back slowly: after everything had stopped for 60 seconds and the cache was lost, it took 1 to 2 minutes at 3
pages a second, and 10 to 42 at 4.0 (seeds 1 to 8). So stay well below.

A retry budget makes `a` smaller: with 10% there are at most 1.1 attempts for each page, however many are allowed. A circuit
breaker is not in the formula. While it is open nothing is sent, and how long that is depends on chance (example 7).

With three attempts, and customers who press reload once, `a` is 6. The hidden capacity of this shop is 25 / 6 = 4.2 pages a
second. It advertises 100.

### Loop one: retries

The shop waits one second for a price and then asks again, three attempts in all. While the price service is well, 2% more calls
hide 2% of lost ones. When it has a line of more than a second, *every* call takes too long. Then every page asks three times. 60
pages a second become 180 calls, the service can do 100, and the line gets longer. The workers do not know that the shop has given
up. They work on calls that nobody waits for, and that is all they do.

It takes two things: a line that is longer than the callers are patient (`line > Cp x 1 s`, so 100 calls), and more calls than can
be done (`load x a > Cp`). A trigger makes the first. The load decides about the second. A stop of `d` seconds leaves a line of
`load x (d + (d - 1) + (d - 2))` calls, and a bracket below 0 counts as 0. At 60 pages a second 1.33 seconds are enough: `60 x
(1.33 + 0.33) = 100`.

### Loop two: a cold cache

A price that is not in the cache needs a query. The price service waits 0.8 seconds for it. If the row comes later, nobody is
there, and in the shop as usually built the row is thrown away. That looks harmless. But if the database has a line of more than
0.8 seconds, *every* row comes too late, so nothing is put into the cache any more. What is in there runs out within 30 seconds.
More questions miss, more queries wait, and the line does not get shorter. The database works at its limit and fills nothing.

After a trigger there is a race. The line at the database drains, because most questions are still answered by the cache. At the
same time the cache cools down, so the line drains more slowly every second. The line wins, and the shop is stuck, if at the end of
the trigger it is longer than

```text
b0 > Cd x Tf + (Cd - L a (1 - h))^2 x TTL / (2 L a h)
```

with `Tf` = 0.8 s, how long the price service waits, `L` the load, and `h` what is *left* of the hit ratio when the trigger ends.
The first part is the line that is still harmless. The second part is how much can drain before the cache is too cold. If its
bracket is not above 0, the line does not drain at all, and the second part is 0. The race only matters when `L a` is above `Cd`:
below that, even an empty cache is no danger. It is an estimate, because it takes the cache to cool evenly.

### Loop three: work for people who have left

First come, first served is fair, and in a long line it is useless. Whoever is served has waited longest, and is the most likely to
have left. The line in front of the price service can be full of calls whose customers went away long ago, and the ones who are
still there stand at its end.

**This one is not a loop by itself.** As long as fewer calls come than can be done, the line gets shorter, and after `(line - what
is still in time) / (Cp - load)` seconds the shop is well again. At 90 pages a second and after a stop of ten seconds, that is 80
seconds by this formula and 85 measured. It is a long outage, not an endless one. It becomes endless with one more ingredient:
people who press reload, or work that gets slower when the line is long, because of memory, locks or scans. Example 4 measures all
three cases.

### When they meet, they multiply

Each loop alone divides the capacity by a small number. Together they multiply: three attempts times two pages times a cache that
answers nothing. That is why 100 becomes 4. They also start one another. In example 5 only the database stops, for five seconds,
and within twelve seconds all three loops are closed.

### What breaks a loop

A loop goes on because work is done for nobody. So the best brakes let a worker only touch work that somebody waits for: a **short
line** (more than half a second of work is refused at once), **dropping what has expired** or **passing the deadline on**, and
**newest first**, once there is a line. Two others work as well: a **limit on the pages inside**, if it is low enough, and, for
loop two only, **one fetch per product** together with **keeping rows that come late**. The rest (fewer attempts, a retry budget,
backoff, old prices, more servers) only makes the numbers better, and with enough load the loop is still closed. A **circuit
breaker** is in between: it ends two or four of the five cases of example 7, depending on its settings. Example 7 measures all of
them, and what each one costs on a quiet day.

### How the guard sees it

Three things look alike on a dashboard: a shop that is stuck, a shop with more customers than it can serve, and a shop with a slow
database. The errors are high in all of them. They need different answers, so the judge looks at what the *workers* do. It reads
the counters of all services once a second:

| What the judge sees | State | What to do |
|---|---|---|
| 90% of the pages that were let in are good, load below the hidden capacity | `healthy` | nothing |
| the same, load above it | `fragile` | warn. Nobody is hurt yet |
| pages fail, and workers are missing or slower than usual | `cause_still_there` | repair that |
| pages fail, and more *people* come than it can serve on its best day | `too_much_load` | limit, or add servers |
| pages fail, and the workers have little to do | `broken` | look for a fault, this is no loop |
| pages fail, the prices or the database are busy, and the line will be gone within 20 s | `draining` | wait |
| pages fail, one of the two is at least 70% busy, nothing is slow, nothing gets better | `stuck` | recover |
| no page ended in the last second: nobody asked, or everybody still waits or was refused | `quiet` | nothing |
| a service does not answer the guard | `blind` | nothing, and say so |

A page that the gateway refused for want of room, or for the limit of the guard, is not counted in these 90%. So a shop can be
`healthy` behind a door that is nearly closed. Those pages are in `pages_total{result="full"}` and `{result="limited"}`. "Pages
fail" means that fewer than 90% of them are good. "Busy" is measured against what the workers can do today, not on paper: slower
prices keep them just as busy (`test_bug_workers_that_have_become_slower_look_idle`).

"Usual" is learned from good seconds only. A bad minute must not teach the judge that bad is normal
(`test_a_bad_minute_teaches_nothing`). And somebody who presses reload is not one more customer. If reloads are counted as people,
a stuck shop looks like a popular one (`test_bug_reloads_counted_as_people_make_a_stuck_shop_look_busy`). Neither is a script that
asks far above the limit of one customer. What that limit refuses costs nothing, and it is not counted as load
(`test_bug_one_script_that_is_refused_all_day_stops_every_recovery`).

### The way out

```text
cut          let in 60% of the hidden capacity, checkouts first
no_retries   one attempt for each page until all is over
empty        throw away everything that waits. Nobody waits for it any more
warm         load the popular products, three queries at a time
raise        every 3 s a tenth of the capacity more, as long as 90% of the pages are good. If not: back to "cut"
watch        everybody is back. Look for 10 s
lift         take the limits away
```

Each step opens a loop, and the order makes sure that it stays open. If you empty the lines while the door is open, they are too
long again within seconds. If the retries are still on when the lines are emptied, the pages inside send them again. If people come
back before the cache is warm, only as many may come as the database can carry.

### Two guards, one notebook

A guard that can take away 96% of the traffic is itself a danger. So:

* **It is never on the way of a request.** It only gives orders: a limit at the door, retries off, empty the lines, warm the
  cache. If it dies, the services go on with the last orders they have.
* **It writes a step down before it does it.** Another guard can then go on from there. Every step can be done twice without harm.
* **Only one acts.** The notebook gives out a lease of five seconds and a term, a number that goes up with each new holder. The
  services remember the highest term they have seen and refuse orders with a lower one. A guard that slept through its lease finds
  that out before it can lift the limit of its successor (`test_bug_guard_that_wakes_up_lifts_the_limit_of_another_one`). Within a
  term each order has a number that goes up, and is taken once (`test_bug_a_recorded_order_brings_the_old_limit_back`).
* **A person outranks it.** The button, a lever, "empty" and "warm" each take a new term, so no older order of a guard is taken
  any more. A hand on a lever ends a running recovery, and the guard does not begin another one for a minute
  (`test_bug_the_guard_moves_back_what_a_person_has_moved`).
* **The switch is for one guard.** A guard that is switched off goes on looking, and if it holds the lease, it keeps it: then the
  other one does not act either. If the other one is in charge (`in_charge` in `GET /admin/status`), switch that one off.
* **It waits.** Five looks in a row must say `stuck`, and after a recovery it rests for a minute. The end of the last recovery is
  in the notebook, so the second guard keeps that rest as well (`test_bug_the_second_guard_knows_nothing_of_the_rest`).

The same idea of a leader with a lease is built in full in [leader election](../../leader-election/), and serving on with the last
settings in [control plane and data plane](../control-plane-data-plane/).

### One clock, moved by hand

Outages are about time, and tests about time are easily wrong on a busy machine. All services are written as "do this at time t" on
one [loop](metastable/loop.py). A simulation jumps from event to event. `make run` follows the real clock. A test over real HTTP
moves the clock itself, and before each step it waits until every message that is on its way has arrived. So a test can hold the
shop in the stuck state for thirty seconds of its time, over real sockets, on any machine, and the result is the same.

## Worked examples

Run them all with `make examples`; it takes a minute and a quarter with four processors, prints these tables and checks what this
page says about them.

In the examples "stuck" is measured like this: fewer than half of the visits get their page and the waiting lines, at least a
second of work long, have stopped getting shorter, or that it is still not over at the end of the experiment. That end comes five
minutes after the trigger, in example 7 after three and in example 8 after two. The time in a table is from the end of the trigger
to the first second from which on it stays well. `0 s` means that it is well from the first second after the trigger. During the
trigger itself most visits fail all the same. The drills count differently: example 9 from the first thing that is done, and
example 10 from the beginning of the trigger. "Still down" there means until the experiment ends, 200 seconds after that first
action or 190 after that beginning.

Each number is from one run with a fixed seed. A square, a cell or a second near a border can be another one with other
customers. Where that matters, it says so.

### 1. The same page in three states (`one_request.json`, `front_door.json`)

60 pages a second. Price servers and database stop for five seconds. Mia opens a product that few people ask for: before the stop,
one second into it, and ten seconds after it has ended.

| The shop is | Status | The page took | Attempts | Queries | Work done for it | Of that, after the customer had left |
|---|---|---|---|---|---|---|
| healthy | 200 | 0.31 s | 1 | 1 | 240 ms | 0 ms |
| during the trigger | 504 | 3.00 s | 3 | 1 | 320 ms | 320 ms |
| stuck | 504 | 3.00 s | 3 | 1 | 320 ms | 320 ms |

| The shop is | Attempt | Sent at | Waited for a price worker | Looked up at | Row came at | In time? |
|---|---|---|---|---|---|---|
| healthy | 1 | 0.00 s | 0.01 s | 0.05 s | 0.31 s | yes |
| during the trigger | 1 | 0.00 s | 4.60 s | 4.64 s | 5.12 s | no, the shop gave up at 1.00 s |
| during the trigger | 2 | 1.00 s | 4.84 s | 5.88 s | not needed | no, the shop gave up at 2.00 s |
| during the trigger | 3 | 2.00 s | 5.76 s | 7.80 s | not needed | no, the shop gave up at 3.00 s |
| stuck | 1 | 0.00 s | 34.32 s | 34.36 s | 34.56 s | no, the shop gave up at 1.00 s |
| stuck | 2 | 1.00 s | 36.64 s | 37.68 s | not needed | no, the shop gave up at 2.00 s |
| stuck | 3 | 2.00 s | 39.28 s | 41.32 s | not needed | no, the shop gave up at 3.00 s |

* **Healthy**: 40 ms for the price service, 200 ms for a query, and a little waiting for a free worker and for the database.
* **Stuck**: her first attempt is looked at after 34 seconds. She left after three. The shop has spent as much work on her as on a
  customer who gets a page, and a third more: 320 ms, and *all* of it after she had gone.
* 3,400 calls wait in front of her first attempt. Attempts 2 and 3 are looked at after 38 and 41 seconds. They find the row in the
  cache, because attempt 1 has just brought it. That costs less, and it is for nobody as well.
* **The database is not the problem in this shop.** The cache kept its prices, it answers about nine of ten questions, and no query
  waits. Retries and reloads alone keep the shop down. In example 9 the cache is lost as well, and then the database is stuck too.
* The 320 ms are three prices and one query. The 4 ms of the shop service for each page are not counted.

Before anything else can go wrong, the front door has to hold:

| Who | Sends | Status | Answer |
|---|---|---|---|
| mia, a member | a page | 200 | mia, 944 cents |
| noor | the same page, from the cache | 200 | noor, 1049 cents |
| noor | buys three | 200 | noor, 1049 cents |
| noor | headers that ask for 99 retries and an hour, while nothing answers | 504 | `too_late`; the shop made 3 attempts |
| nobody | no login | 401 | `login` |
| somebody | noor's login with the name changed | 401 | `login` |
| mia, a member | a login that has ended | 401 | `login_expired` |
| noor | a field that nobody knows | 400 | `bad_request` |
| noor | a product that does not exist | 404 | `no_such_product` |
| noor | 60 more made-up products, one every 0.1 s | 429 | `rate_limit`; 8 reached the database, 52 refused |
| noor | 30 pages in one moment | 429 | `rate_limit`; 10 served, 20 refused, retry after 1 s |
| inside the network | a call to the price service, not signed | 401 | `unsigned` |
| inside the network | a signed call with another product | 401 | `unsigned` |
| inside the network | a recorded call, sent again after a minute | 401 | `old_signature` |
| inside the network | an order of the guard, signed with the key for calls | 401 | `unsigned` |

### 2. Loop one: retries (`retries.json`)

The cache always answers here, and nobody presses reload. The price servers stop for five seconds at 60 pages a second, with three
attempts:

| Seconds since the stop began | Visits/s | Attempts/s | Prices looked up/s | Useful pages/s | Prices waiting |
|---|---|---|---|---|---|
| -5 to 0 | 61 | 61 | 60 | 60 | 1 |
| 0 to 5 | 62 | 146 | 1 | 1 | 728 |
| 5 to 10 | 59 | 177 | 100 | 0 | 1,111 |
| 10 to 15 | 64 | 193 | 100 | 0 | 1,577 |
| 15 to 20 | 62 | 185 | 100 | 0 | 2,000 |
| 20 to 25 | 63 | 189 | 100 | 0 | 2,444 |
| 25 to 30 | 58 | 175 | 100 | 0 | 2,817 |
| 30 to 35 | 66 | 199 | 100 | 0 | 3,311 |

After the stop the workers do 100 prices a second, more than the 60 that are needed. Not one of them is in time. Offered are 175 to
200, because 60 pages ask three times.

| Attempts allowed | Sent, by the formula | After a stop of 5 s | Capacity / allowed | Capacity / sent | Hidden capacity, measured | Shortest stop that is enough: formula, measured |
|---|---|---|---|---|---|---|
| 1 | 1 | 5 s | 100.0 | 100.0 | 98.3 | none |
| 2 | 2 | **stuck** | 50.0 | 50.0 | 48.0 | 1.3 s, 1.4 s |
| 3 | 3 | **stuck** | 33.3 | 33.3 | 32.0 | 1.3 s, 1.4 s |
| 4 | 3 | **stuck** | 25.0 | 33.3 | 32.0 | 1.3 s, 1.4 s |
| 5 | 3 | **stuck** | 20.0 | 33.3 | 32.0 | 1.3 s, 1.4 s |

* **Two attempts are enough** to stay down at 60 pages a second. One attempt recovers: 60 is less than 100.
* **The simple formula, capacity / attempts, is wrong from four attempts on.** The page is over after three seconds, so with a
  timeout of one second the fourth and fifth attempt are never made, whatever the settings say. Divide by what is really sent.
* The measured capacity is 2 to 4% below the formula. Close to it the line drains so slowly that it counts as stuck, and customers
  come at random, not evenly.

Does it help to wait before asking again?

| Pause before a retry, with jitter | Sent, by the formula | Formula | Hidden capacity, measured | Shortest stop that is enough |
|---|---|---|---|---|
| none | 3 | 33.3 | 32.0 | 1.4 s |
| up to 0.1 s, doubling | 3 | 33.3 | 32.0 | 1.4 s |
| up to 1 s, doubling | 2 | 50.0 | 42.6 | 1.6 s |
| up to 8 s, the page waits 30 s | 3 | 33.3 | 32.0 | 2.2 s |

**Backoff with jitter does not break this loop.** A pause of up to 0.1 seconds changes nothing. A pause of up to a second helps,
but not because of the pause: with it fewer attempts fit into the three seconds. The formula takes the average pause and says two.
In the stuck shop three pages in four send two attempts and one still sends three. That is 2.25 for each page, so the danger is
near 44 and not at 50. (Without a pause every page sends all three.) Give the page thirty seconds, as a background
job has, and the danger is back at 32 pages a second. It then takes a stop of 2.2 seconds and not 1.4. Backoff spreads a wave. It
does not make the work less, and here the work is the problem.

### 3. Loop two: a better cache makes a more fragile shop (`cold_cache.json`)

One attempt and no reload. In the first table there are enough price workers (24), so that only the database can be the limit. It
changes how long a price is kept, and with it the hit ratio.

| Prices are kept for | Hit ratio at that load | Advertised: 25 / (1 - hit ratio) | Advertised, measured | Hidden: formula | Hidden, measured |
|---|---|---|---|---|---|
| 0 s | 0% | 25.0 | 23.4 | 25.0 | 22.9 |
| 5 s | 45% | 45.1 | 41.9 | 25.0 | 23.5 |
| 10 s | 63% | 68.4 | 60.5 | 25.0 | 22.9 |
| 15 s | 77% | 108.1 | 96.1 | 25.0 | 22.9 |
| 18 s | 83% | 143.8 | 125.8 | 25.0 | 22.9 |

**This is the most important table of the lesson.** From top to bottom somebody makes the cache better. The shop serves five times
as many people with the same database, and everybody is pleased. The hidden capacity has not moved. At 100 pages a second the shop
that keeps prices for 18 seconds is fine, and the moment its cache is lost, it asks for 100 queries a second, four times what the
database can do. (The hit ratio is the one at the highest load that the row can serve. With fewer visits it is lower.)

Then a price is kept for 30 seconds again, the price service has its usual four workers, and different things go wrong:

| What happens | 20 pages/s | 30 pages/s | 60 pages/s |
|---|---|---|---|
| cache lost | 0 s | 0 s | **stuck** |
| half of the cache lost | 0 s | 0 s | 0 s |
| database stops 10 s | 5 s | **stuck** | **stuck** |
| cache lost, database stops 10 s | 41 s | **stuck** | **stuck** |

* Losing half of the cache does no harm, not even at 60 pages a second. Losing all of it at 30 is no problem either: the
  queries have to wait for a moment, but never as long as 0.8 seconds, so their rows are kept and the cache fills.
* A database that stops for ten seconds is worse than a flushed cache, although nothing has been flushed.

This is that case at 30 pages a second. The cache was 75% warm at the beginning. The shop needs half a minute to fall, and it falls
*after* the database is back:

| Seconds since the stop began | Visits/s | Hit ratio | Queries/s | Queries waiting | Useful pages/s |
|---|---|---|---|---|---|
| -5 to 0 | 33 | 75% | 8 | 0 | 33 |
| 0 to 5 | 29 | 65% | 10 | 50 | 20 |
| 5 to 10 | 32 | 52% | 15 | 121 | 16 |
| 10 to 15 | 28 | 46% | 15 | 71 | 13 |
| 15 to 20 | 32 | 35% | 20 | 48 | 11 |
| 20 to 25 | 31 | 18% | 25 | 49 | 6 |
| 25 to 30 | 29 | 9% | 26 | 53 | 3 |
| 30 to 35 | 29 | 0% | 29 | 76 | 0 |
| 35 to 40 | 28 | 0% | 29 | 96 | 0 |

### 4. Loop three: late work, alone and with help (`late_work.json`)

One attempt, and the cache always answers. The price servers stop for ten seconds, for four kinds of waiting line:

| Case | Line | 60 pages/s | 80 pages/s | 90 pages/s |
|---|---|---|---|---|
| alone | first come, first served | 14 s | 35 s | 85 s |
| alone | drop expired work | 0 s | 0 s | 0 s |
| alone | newest first | 0 s | 0 s | 0 s |
| alone | short line | 0 s | 0 s | 0 s |
| people press reload once | first come, first served | **stuck** | **stuck** | **stuck** |
| people press reload once | drop expired work | 0 s | 0 s | 2 s |
| people press reload once | newest first | 0 s | 0 s | 0 s |
| people press reload once | short line | 0 s | 0 s | 0 s |
| a long line makes work slower | first come, first served | 193 s | **stuck** | **stuck** |
| a long line makes work slower | drop expired work | 0 s | 14 s | **down**, 78% served |
| a long line makes work slower | newest first | 0 s | **down**, 79% served | **down**, 69% served |
| a long line makes work slower | short line | 0 s | 1 s | 10 s |

* **Alone it drains.** With first come, first served it takes 14 to 85 seconds. That is a bad outage, and it ends by itself.
* **With people who press reload once it is stuck**, at 60 pages a second as well: 120 calls for 100 places.
* **If a long line makes each price up to 1.6 times slower**, the service can do 62.5 a second and not 100. At 60 it crawls back
  in three minutes, at 80 it never does. Here "newest first" helps only half: it serves the right people, 79% of them at 80 and
  69% at 90, but the old work stays in the line, and the line makes each price slow. Dropping expired work serves 78% at 90: a
  line of one second is already long enough to be slow. **The short line is the only one that comes back everywhere**, and at 90
  it is close: 10 seconds here, 1 to 72 with other customers (seeds 1 to 8).

How long the line takes alone can be calculated:

| Load | Formula: (line - 100) / (100 - load) | Measured |
|---|---|---|
| 60 pages/s | 12.5 s | 14 s |
| 80 pages/s | 35.0 s | 35 s |
| 90 pages/s | 80.0 s | 85 s |

| Case | Hidden: formula | Hidden, measured |
|---|---|---|
| alone | 100.0 | 98.3 |
| people press reload once | 50.0 | 49.1 |
| a long line makes work slower | 62.5 | 60.1 |

### 5. All of them together (`together.json`)

| Loops | Attempts x pages for one visit | The limit is the | Advertised | Hidden: formula | Hidden, measured |
|---|---|---|---|---|---|
| retries (3 attempts) | 3 x 1 | price | 100 | 33.3 | 32.0 |
| cold cache | 1 x 1 | database | 100 | 25.0 | 24.6 |
| late work, with reloads | 1 x 2 | price | 100 | 50.0 | 49.1 |
| retries and cold cache | 3 x 1 | database | 100 | 8.3 | 8.2 |
| retries and reloads | 3 x 2 | price | 100 | 16.7 | 16.0 |
| cold cache and reloads | 1 x 2 | database | 100 | 12.5 | 12.3 |
| all three | 3 x 2 | database | 100 | 4.2 | 3.7 |
| retries, with a budget of 10% | 1.1 x 1 | price | 100 | 90.9 | 89.3 |
| all three, with a budget of 10% | 1.1 x 2 | database | 100 | 11.4 | 11.2 |

The factors multiply, and the limit moves from the price service to the database as soon as the cache can go cold. The formula is
within 12% everywhere, most of the time within 5%. The last two rows show what a retry budget of 10% does: it takes the
retries almost out of the product, and on an ordinary day it costs nothing (example 7).

Who starts whom? At 60 pages a second the database stops for five seconds. Nothing else is touched. The seconds count from the
beginning of that stop, and "more" means at least half as many again:

| Second | What gives way |
|---|---|
| 2 | queries wait longer than the price service does |
| 4 | the shop sends more attempts than pages |
| 6 | the cache answers less than half |
| 8 | prices that are in the cache come too late as well |
| 12 | people press reload: more pages than visits |

The price servers have never been broken, and after eight seconds they are a second bottleneck. From then on ten times the database
alone no longer helps. Ten times the price servers alone would not have helped at any time.

### 6. The map (`danger_map.json`)

This is the map for all three loops together, load in rows, the size of the shock in columns. The size is depth times duration: how
many seconds of capacity are lost. A number is the time until all is well, **stuck** is stuck, `ok` is at most five seconds. `!`
marks a square in which the formula had said something else. Each square is one run. The squares at the border change with other
customers, the ones far from it do not.

| all three: load | 1 s | 2 s | 3 s | 5 s | 8 s | 12 s | 20 s | 30 s |
|---|---|---|---|---|---|---|---|---|
| 90 | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 80 | ok ! | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 70 | ok ! | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 60 | ok | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 50 | ok | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 40 | ok | ok ! | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 30 | ok | ok ! | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 20 | ok | ok ! | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** | **stuck** |
| 10 | ok | ok | ok ! | ok ! | ok ! | **stuck** | **stuck** | **stuck** |

The maps of the single loops are drawn in the [image above](docs/algorithms.png) and printed by `make examples`. How often was the
prediction wrong?

| Loop | Squares | Prediction wrong | Of these, wrong about stuck |
|---|---|---|---|
| retries | 72 | 5 | 2 |
| cold cache | 72 | 6 | 4 |
| late work | 72 | 0 | 0 |
| all three | 72 | 8 | 8 |

* **To the left** a shock is harmless at nearly every load: the line it leaves is shorter than the callers are patient. (The first
  column takes half of the price workers and three of the five queries for two seconds, all others are a full stop.)
* **To the right** only the load counts. Below the hidden capacity the shop comes back from thirty seconds of nothing, sometimes
  after minutes. Above it, a stop of two to twelve seconds is enough, and the higher the load, the shorter,
  apart from chance at the border.
* **"All three" has nothing between "ok" and stuck.** At 60 pages a second, half of the workers can go for two seconds and nobody
  loses a page. It only gets slower: the median page of these seconds takes 0.26 s and not 0.04. All of them for two seconds is the
  end.
* **Where the formula is wrong** is always at the border. It assumes that everybody who comes during a shock makes all attempts.
  With half of the workers still there, some are served in time. So for retries and for all three it calls the first column stuck
  at 70 and 80 pages a second, and it is not. For all three it also counts queries that never reach the database during the stop,
  because the price servers stand still as well. So it says "stuck" too early for short stops at 10 to 30 pages a second. For the
  cold cache it counts the queries of the stop with the hit ratio from before it, although the cache cools all the time. The rest
  is chance: at 40 pages a second and two seconds, seven of eight runs of all three were stuck, as the formula says (seeds 1 to 8),
  and the one in this map was not. When it is wrong about stuck, it is too careful 12 times of 14 in this run.

### 7. Which fix breaks which loop? (`which_fix.json`)

Now 80 pages a second, four fifths of what is advertised. Each fix alone, against each loop alone, and against all three. What
happens in each column:

* **retries** and **late work and reloads**: the price servers stop for five seconds;
* **cold cache, all lost**: the cache is lost, and the database stops for five seconds;
* **cold cache, database stopped**: the database stops for ten seconds, and the cache is left alone;
* **all three**: both stop for five seconds, and the cache is lost.

"**down**, 26% served" means that it is not over after three minutes, and that 26% of the visits of the last half minute got a
page.

| Fix | retries | cold cache, all lost | cold cache, database stopped | late work and reloads | all three |
|---|---|---|---|---|---|
| nothing | **stuck** | **stuck** | **down**, 7% served | **stuck** | **stuck** |
| retry budget, 10% | 30 s | **stuck** | **down**, 7% served | **stuck** | **stuck** |
| fewer attempts: 2 instead of 3 | **stuck** | **stuck** | **down**, 7% served | **stuck** | **stuck** |
| no retries at all | 18 s | **stuck** | **down**, 7% served | **stuck** | **stuck** |
| backoff with jitter | **stuck** | **stuck** | **down**, 7% served | **stuck** | **stuck** |
| circuit breaker, half of 20 calls | 1 s | 75 s | 69 s | 0 s | **down**, 26% served |
| circuit breaker, all of 50 calls | 2 s | **down**, 11% served | **down**, 18% served | 1 s | **stuck** |
| deadline passed on | 0 s | 4 s | 0 s | 0 s | 38 s |
| drop expired work | 0 s | 4 s | 0 s | 0 s | 50 s |
| the same, 1 s at the database | 0 s | **down**, 7% served | **down**, 39% served | 0 s | 50 s |
| newest first | 0 s | 4 s | 0 s | 0 s | 2 s |
| short line, half a second | 0 s | 5 s | 1 s | 0 s | 6 s |
| admission limit, 25 pages inside | 1 s | 89 s | 107 s | 0 s | **stuck** |
| admission limit, 10 pages inside | 1 s | 85% served, the door refuses the rest | 85% served, the door refuses the rest | 0 s | 12 s |
| one fetch per product | **stuck** | **down**, 5% served | **down**, 8% served | **stuck** | **stuck** |
| serving old prices | **stuck** | **down**, 8% served | 91% served, but the lines stay full | **stuck** | **stuck** |
| late answers fill the cache | **stuck** | **down**, 46% served | **down**, 52% served | **stuck** | **stuck** |
| one fetch and late answers | **stuck** | 12 s | 5 s | **stuck** | **stuck** |
| twice the price servers | **stuck** | **stuck** | **down**, 6% served | 11 s | **stuck** |
| twice of everything | **stuck** | **stuck** | **down**, 6% served | 11 s | **stuck** |
| the usual fixes | 1 s | 75 s | 81 s | 0 s | **down**, 24% served |
| every fix | 1 s | 3 s | 0 s | 0 s | 4 s |

And its price on an ordinary day: 2% of the calls are lost, and once a minute there are two seconds with half as many people again.

| Fix | Pages that failed | p50 | p99 | Attempts per page | Old prices | Servers |
|---|---|---|---|---|---|---|
| nothing | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| retry budget, 10% | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| fewer attempts: 2 instead of 3 | 0.03% | 60 ms | 476 ms | 1.018 | 0.0% | as before |
| no retries at all | 1.83% | 58 ms | 449 ms | 1.0 | 0.0% | as before |
| backoff with jitter | 0.0% | 61 ms | 472 ms | 1.019 | 0.0% | as before |
| circuit breaker, half of 20 calls | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| circuit breaker, all of 50 calls | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| deadline passed on | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| drop expired work | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| the same, 1 s at the database | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| newest first | 0.06% | 49 ms | 1,054 ms | 1.035 | 0.0% | as before |
| short line, half a second | 0.04% | 60 ms | 474 ms | 1.019 | 0.0% | as before |
| admission limit, 25 pages inside | 0.86% | 58 ms | 338 ms | 1.019 | 0.0% | as before |
| admission limit, 10 pages inside | 16.13% | 44 ms | 269 ms | 1.019 | 0.0% | as before |
| one fetch per product | 0.0% | 60 ms | 468 ms | 1.019 | 0.0% | as before |
| serving old prices | 0.0% | 60 ms | 476 ms | 1.019 | 0.0% | as before |
| late answers fill the cache | 0.0% | 60 ms | 478 ms | 1.019 | 0.0% | as before |
| one fetch and late answers | 0.0% | 60 ms | 468 ms | 1.019 | 0.0% | as before |
| twice the price servers | 0.0% | 44 ms | 304 ms | 1.019 | 0.0% | price x2, database x1 |
| twice of everything | 0.0% | 44 ms | 244 ms | 1.019 | 0.0% | price x2, database x2 |
| the usual fixes | 0.0% | 61 ms | 472 ms | 1.019 | 0.0% | as before |
| every fix | 0.18% | 61 ms | 427 ms | 1.018 | 0.0% | as before |

* **What everybody does first does nothing.** Fewer attempts (two and not three), backoff with jitter, one fetch per product and
  serving old prices alone break no loop at this load. (Old prices hide one: 91% get a page while the database stays full.)
  Neither does **twice the hardware**, except for late work: 80 pages times three attempts is more than 200 prices, and 80 pages
  with an empty cache are more than 50 queries.
* **A retry budget breaks loop one, and only loop one.** It costs nothing on a good day. Take it, and do not stop there.
* **What breaks all of them** is any rule that keeps old work away from the workers: a short line, passing the deadline on,
  dropping what has expired, newest first. The first three cost next to nothing here. Newest first doubles the p99, because of the
  two busy seconds in each minute: a line grows, and whoever is overtaken in it waits until it has gone.
* **The age limit has to be the right one.** "Drop expired work" with 1 second at the database, where the price service waits 0.8,
  leaves the cold cache down: most queries that are done end just after the price service has stopped waiting. This was a bug in
  this lesson, and now it is a row in the table and a test (`test_bug_age_limit_of_the_database_line_taken_from_another_service`).
* **Two halves make a whole.** One fetch per product does not help, because the row is thrown away. Keeping late rows does not help
  enough, because the same product is asked for many times. Together they repair the cache in 5 to 12 seconds.
* **A limit on the pages inside** works for sure if it is below `hidden capacity x deadline`: here 4.2 x 3 = 12. With 10 inside no
  loop is left in any column. But this door is too small for 80 pages a second. It sends 15% of the people away as soon as many
  prices need a query, with or without a shock, and 16% on an ordinary day. With 25 the ordinary day loses 0.86%, and the bad one
  is not over. One number cannot do both. The guard has the same problem and another lever: it never counts pages inside, it
  changes how many *a second* come in, few at first and then more and more.
* **Circuit breaker**: with half of 20 calls it opens early and breaks loop one and three within a second. The cold cache needs
  more than a minute, 69 to 75 seconds: while the breaker is open the line at the database is gone and nothing fills the cache,
  and each look lets a few pages through that fill a little of it. How long that takes is chance. With other customers it was 69
  to 137 seconds after the lost cache, and once in eight runs not within three minutes (seeds 1 to 8). With all three loops it
  stays between open and closed, 26% served. Set to "all of 50 calls" it hardly ever opens against a cold cache, and does not help
  there.
* **The usual fixes** (small backoff, breaker, a line of two seconds) are down after the big shock, with 24% served. The reason is
  the line at the *database*. The price service waits 0.8 seconds and the query itself takes 0.2, so whoever waits for more than
  0.6 seconds in that line gets the row too late. With half a second there the shop is back after 21 seconds, even with two
  seconds in front of the prices.
* **Every fix together** is back within four seconds and fails 0.18% on the ordinary day. Most of that is its limit of 60 pages
  inside, which is full in the two busy seconds (`test_most_of_the_price_of_every_fix_is_the_limit_on_pages_inside`).

### 8. Seeing it before it happens (`early_warning.json`)

A day of growing traffic for a shop that has repaired its cache and allows two attempts: its hidden capacity is 50. At two and
three in the night a backup makes the database three times slower. The last column is the truth, found by an experiment in each
hour: the price servers stop for three seconds. Ten of the 24 hours:

| Hour | Pages/s | CPU | Errors | p99 | Hidden capacity, estimated | After a stop of 3 s |
|---|---|---|---|---|---|---|
| 2:00 | 12 | 13% | 0.0% | 988 ms | 16.7 | at once |
| 6:00 | 22 | 21% | 0.0% | 249 ms | 50.0 | at once |
| 9:00 | 44 | 44% | 0.0% | 258 ms | 50.0 | slowly |
| 10:00 | 50 | 49% | 0.0% | 271 ms | 50.0 | slowly |
| 11:00 | 52 | 52% | 0.0% | 297 ms | 50.0 | **stuck** |
| 12:00 | 58 | 59% | 0.0% | 271 ms | 50.0 | **stuck** |
| 15:00 | 60 | 60% | 0.0% | 283 ms | 50.0 | **stuck** |
| 18:00 | 82 | 82% | 0.0% | 347 ms | 50.0 | **stuck** |
| 19:00 | 87 | 87% | 0.0% | 336 ms | 50.0 | **stuck** |
| 22:00 | 45 | 45% | 0.0% | 271 ms | 50.0 | slowly |

At eleven the processors are half busy and there is no error. It is the first hour in which three bad seconds would end the day.
(The other hour of the backup, 3:00, comes back slowly, after 11 seconds.)

| Alarm | First fires at | Right (hours) | Missed (hours) | False (hours) |
|---|---|---|---|---|
| CPU above 80% | 18:00 | 3 | 8 | 0 |
| errors above 1% | never | 0 | 11 | 0 |
| p99 above 500 ms | 2:00 | 0 | 11 | 2 |
| load above the hidden capacity | 11:00 | 11 | 0 | 0 |

The usual alarms ask "are we hurt?". CPU above 80% fires at 18:00, seven hours late. Errors never fire. The p99 fires twice, for
the backup at night, when the shop would have come back by itself. Only the question "could we get back?" has the right answer in
all eleven hours.

**How good is the estimate?** The guard reads costs, workers and hit ratio from live counters. The rest it has been told.

| What is different from the settings on paper | Estimate from the paper | Estimate from live numbers | Measured |
|---|---|---|---|
| nothing is different | 50.0 | 50.0 | 48.0 |
| the hit ratio falls (time to live 10 s, not 30) | 50.0 | 50.0 | 48.0 |
| a release makes each price 40% slower | 50.0 | 35.7 | 34.3 |
| one of the four price servers is gone | 50.0 | 37.5 | 36.0 |
| people press reload, and nobody told the guard | 50.0 | 50.0 | 24.6 |
| somebody has set three attempts | 50.0 | 50.0 | 32.8 |

It follows everything that shows on a good day: slower code, missing servers. **It cannot see what only happens on a bad day.**
Nobody presses reload while the shop is fine, so nobody has counted it, and the estimate is twice too high. The same goes for a
retry that somebody has added in another layer. Ask for these numbers, and measure.

**A safe way to measure**: take one of ten instances that serve 60 pages a second each. Begin with half of its traffic, add five
pages a second at a time, and stop it for two seconds each time. When it does not come back, take its customers away until it is well.

| Pages/s on one of ten instances | Stopped for 2 s, it |
|---|---|
| 30 | came back |
| 35 | came back |
| 40 | came back |
| 45 | came back |
| 50 | **did not come back** |

The danger is between 45 and 50, and the formula says 50. The test takes 164 seconds and costs 1,613 pages. That is 1.64% of what
ten instances with 60 pages a second each serve in that time. One run is one run: with other customers the step at 50 can go well
too (once in eight runs, seeds 1 to 8). Take the lower number.

### 9. The drill (`recovery_drill.json`)

The shop as usually built, 60 pages a second, people press reload once. The database and the price servers stop for five seconds,
and the cache is lost. Thirty seconds after that is over, the shop is stuck. This is where the clock starts. What do you do?

| What is done | Down for | Visits lost | Times it fell back |
|---|---|---|---|
| the right order | 23 s | 1,058 | 0 |
| wait and hope | **still down** | 11,687 | 0 |
| restart everything | **still down** | 11,568 | 0 |
| three times the price servers | **still down** | 11,687 | 0 |
| flush the cache | **still down** | 11,687 | 0 |
| empty the lines, and nothing else | **still down** | 11,597 | 0 |
| cut, empty, and everybody back at once | **still down** | 11,648 | 0 |
| the right order, without warming | 18 s | 772 | 0 |
| the lines emptied before the retries stop | 29 s | 1,248 | 0 |

* **Waiting** costs everything. So does **restarting**: ten seconds without customers, and then all of them meet an empty cache.
* **Three times the price servers** do not help. They can do 300 prices a second, and the stuck shop asks for 360: 60 visits, two
  pages, three attempts. With seven times as many the line at the price service goes, and the same people wait at the database. It
  would take both, more price servers and a much larger database.
* **Emptying the lines, and nothing else**: the people are still at the door, and the cache is still empty. The same with
  **everybody back at once** after ten quiet seconds.
* **The right order** works, and here it is step by step. The first column is the second in which a step begins, the other numbers
  are from its last second:

| Second | Step | Let in/s | Prices waiting | Queries waiting | Hit ratio | Useful pages/s |
|---|---|---|---|---|---|---|
| 0 | stuck | no limit | 8,549 | 1,512 | 8% | 0 |
| 0.5 | cut | 2.5 | 8,739 | 1,587 | 0% | 0 |
| 1 | no_retries | 2.5 | 8,642 | 1,662 | 0% | 0 |
| 2 | empty | 2.5 | 0 | 0 | 17% | 2 |
| 3 | warm | 2.5 | 0 | 0 | 33% | 4 |
| 9 | raise | 2.5 | 0 | 0 | 33% | 3 |
| 12 | raise | 12.5 | 0 | 0 | 54% | 13 |
| 15 | raise | 22.5 | 0 | 0 | 86% | 24 |
| 18 | raise | 32.5 | 0 | 0 | 70% | 35 |
| 21 | raise | 42.5 | 0 | 0 | 86% | 40 |
| 24 | raise | 52.5 | 0 | 0 | 83% | 55 |
| 27 | raise | 62.5 | 0 | 0 | 92% | 52 |
| 30 | watch | 62.5 | 0 | 0 | 84% | 61 |
| 40 | lift | no limit | 0 | 0 | 83% | 64 |

**How low must the load go?** These runs did not warm the cache, and raised by 3.3 pages a second each second:

| Begin with (pages/s) | Down for | Visits lost | Times it fell back |
|---|---|---|---|
| 2.5 | 18 s | 772 | 0 |
| 12.5 | 15 s | 593 | 0 |
| 25 | 12 s | 361 | 0 |
| 30 | 9 s | 328 | 0 |
| 37.5 | 7 s | 247 | 0 |
| 50 | 13 s | 545 | 2 |
| 100 | **still down** | 4,267 | 40 |

The hidden capacity is 4.2, and a start with 30 works, even one with 37.5. That is no contradiction. With the lines empty and the
retries off, two of the three loops are open, and only the database is left: 25 a second, and a little more as the cache fills. If
you do *not* know in which state you are, take the small number. It costs ten seconds. The big one can cost the evening: at 50 it
fell back twice, and at 100 it never got up.

**How fast may they come back?**

| More every second (pages/s) | Warmed first: down, lost, falls | Not warmed: down, lost, falls |
|---|---|---|
| 0.8 | 74 s, 2,468, 0 | 60 s, 2,204, 0 |
| 1.7 | 41 s, 1,538, 0 | 32 s, 1,216, 0 |
| 3.3 | 23 s, 1,058, 0 | 18 s, 772, 0 |
| 6.7 | 15 s, 812, 0 | 11 s, 506, 0 |
| 13.3 | 12 s, 684, 0 | 31 s, 1,372, 2 |
| 33.3 | 11 s, 618, 0 | **still down**, 8,911, 22 |

This was a surprise. **Warming does not make the best return faster**: 11 seconds with it and 11 without. People warm the cache by
themselves, and the six seconds of warming are mostly seconds of waiting, so every slow return is even a little later with it.
What it buys is safety when the speed is wrong. At 13.3 pages a second more every second, the cold shop falls back twice and takes
31 seconds, and the warmed one 12. At 33.3 it is never against 11 seconds. Warm if the crowd is large and impatient, or if you
cannot control how fast it comes back.

**Another order looks just as good**: first empty the lines, then stop the retries. This lesson had planned it like that. Measured,
it takes 29 seconds and not 23, and loses 18% more pages. While the retries are on, the pages inside put their calls back into the
lines that were just emptied.

### 10. The guard does it alone (`guard_alone.json`)

Four scenes, and in only one of them a recovery is right. The *hasty* guard takes every bad second for a stuck shop. Each scene
has a shop of its own, all with 60 pages a second:

* **stuck**: the shop as usually built, with people who press reload once, and the trigger of example 9;
* **a line that drains**: the shop of loop three alone (one attempt, the cache always answers, no reload). The price servers stop
  for eight seconds;
* **more people**: a shop with a line of half a second. 130 pages a second come for thirty seconds;
* **a slow database**: the same with one fetch per product and late answers in the cache. Every query takes six times as long.

The last two have repaired their loops on purpose. The shop as usually built would be stuck after such a peak, and after such a
slow database too, and then a recovery is right.

| What happens | Guard | Recoveries begun | After | Visits lost | Down for |
|---|---|---|---|---|---|
| stuck | no guard | 0 | never | 11,027 | **until the end** |
| stuck | hasty | 1 | 3 s | 1,344 | 30 s |
| stuck | careful | 1 | 10 s | 1,673 | 32 s |
| a line that drains by itself | no guard | 0 | never | 1,128 | 18 s |
| a line that drains by itself | hasty | 1 | 2 s | 1,368 | 29 s |
| a line that drains by itself | careful | 0 | never | 1,128 | 18 s |
| more people than it can serve, 30 s | no guard | 0 | never | 840 | 27 s |
| more people than it can serve, 30 s | hasty | 1 | 3 s | 1,386 | 30 s |
| more people than it can serve, 30 s | careful | 0 | never | 840 | 27 s |
| a slow database, 30 s | no guard | 0 | never | 763 | 30 s |
| a slow database, 30 s | hasty | 1 | 3 s | 781 | 30 s |
| a slow database, 30 s | careful | 0 | never | 763 | 30 s |

* In the stuck shop the careful guard waits seven seconds longer, and that costs 329 pages. Without a guard it is 11,027.
* In a peak the hasty guard makes a bad half minute much worse: 1,386 pages lost and not 840. It closes the door to people whom the
  shop could have served. The answer to a peak is a limit near the *advertised* capacity, and never one below the hidden one.

How long should it wait? The first column of losses is the price when it is right, the last one the price when it is wrong:

| Rounds it must see it | Visits lost when it is stuck | False starts on a line that drains | Visits lost then |
|---|---|---|---|
| 1 | 1,379 | 1 | 1,161 |
| 3 | 1,504 | 1 | 1,284 |
| 5 | 1,673 | 0 | 1,128 |
| 10 | 1,877 | 0 | 1,128 |
| 20 | 2,520 | 0 | 1,128 |

From four rounds on there is no false start in this scene, and the guard takes five. The number comes from the judge: to see
whether a line gets shorter, it compares it with the first of its last five looks, four seconds ago, and
with fewer looks it cannot know.

A line can also be too long to wait for. When it needs more than 20 seconds to drain, the judge calls the shop stuck and the guard
begins, although it would come back by itself. That costs fewer pages than waiting: after a stop of twenty seconds and not eight
2,146 pages are lost with the guard and 2,795 without, although with the guard the outage ends four seconds later (51 s, not 47).

And if the guard itself dies?

| The first guard dies in | Steps by guard 1, guard 2 | Term | Finished by | Down for | Visits lost |
|---|---|---|---|---|---|
| nobody dies | 15, 0 | 1 | guard-1 | 32 s | 1,673 |
| cut | 1, 13 | 2 | guard-2 | 36 s | 1,905 |
| no_retries | 2, 13 | 2 | guard-2 | 36 s | 1,896 |
| empty | 3, 12 | 2 | guard-2 | 36 s | 1,891 |
| warm | 4, 11 | 2 | guard-2 | 36 s | 1,891 |
| raise | 5, 10 | 2 | guard-2 | 34 s | 1,758 |
| watch | 13, 2 | 2 | guard-2 | 32 s | 1,673 |
| lift | 14, 1 | 2 | guard-2 | 32 s | 1,673 |
| raise, and there is no second guard | 5, 0 | 1 | nobody | **until the end** | 10,669 |

Whenever it dies, the second one goes on from the step in the notebook as soon as the lease has ended. The next step comes up to
four seconds late, and so does the end of the outage. The last line is the price of "keep the last limits": without a second guard
the door stays at 2.5 pages a second. The shop is well and nearly empty, until a person looks. That is still better than a guard
whose death opens the door in the middle of a recovery. It has to be an alarm (see [below](#running-it-in-production)).

## Usage

The formulas and the experiments can be used without the service. Put in your own numbers:

```python
from metastable.formulas import capacity, line_after
from metastable.settings import FULL, USUAL
from metastable.sim.lab import Shock, experiment

# The shop on paper: 86% of the questions are answered by the cache, and people press reload once.
# Here `reloads` is the number of pages that one visit asks for, so one press makes it 2.
paper = capacity(USUAL, hit=0.86, reloads=2)
assert paper.advertised == 100
assert round(paper.hidden, 1) == 4.2 and paper.hidden_limit == "database"

# A stop of two seconds at 60 pages a second and three attempts: how many calls wait when it ends?
assert line_after(load=60, attempts=3, timeout=1.0, rate=100, depth=1.0, duration=2.0) == 180

# Do not believe the paper. Everything stops for five seconds, and the cache is lost.
# In an experiment `reloads` is how often somebody presses reload, so the same people are 1.
shock = Shock(depth=1.0, duration=5.0, where="both", flush=1.0)
assert experiment(USUAL, load=60.0, shock=shock, reloads=1).verdict == "stuck"
assert experiment(FULL, load=60.0, shock=shock, reloads=1).verdict == "at once"

# One change at a time. A line of half a second is enough to come back.
short = USUAL.but(queue_cap=0.5)
assert experiment(short, load=60.0, shock=shock, reloads=1).verdict != "stuck"
```

[settings.py](metastable/settings.py) lists all switches.

## Real-world examples

Only pages that were opened while this was written:

* **The name** comes from [Bronson and others, HotOS
  2021](https://sigops.org/s/conferences/hotos/2021/papers/hotos21-s11-bronson.pdf). Their paper has the two capacities, a retry
  example (a database for 300 queries a second, 280 of load, a ten second outage, and then about 560) and the cache example: a hit
  ratio of 90% lets the application do ten times as much, and none of that is left when the cache is empty. It also tells of a
  network link that kept getting overloaded because the connection pool preferred it: nobody could explain that for more than two
  years, with several outages. No link had failed, and the fix was one line.
* **How often it happens**: [Huang and others, OSDI 2022](https://www.usenix.org/system/files/osdi22-huang-lexiang.pdf) went
  through public incident reports. The [short version in
  ;login:](https://www.usenix.org/publications/loginonline/metastable-failures-wild) says that retries sustained more than half of
  the cases, and that about 45% of the triggers were mistakes of engineers and about 35% spikes of load. The outages lasted from
  1.5 to more than 73 hours, most often four to ten (35% of those that gave a time). In more than half of the cases load was shed
  to get out.
* **Slack, 22 February 2022**: [their report](https://slack.engineering/slacks-incident-on-2-22-22/) is this lesson as a true
  story. A rolling restart of agents emptied parts of a cache during the morning peak. They paused the restart, and it did not
  help: the queries that should have filled the cache timed out, so it stayed empty. They limited how many clients could start,
  raised that limit too far at first, had to go back, and then went up in small steps. They also changed the expensive query.
* **Google**: the SRE book has a chapter on [cascading failures](https://sre.google/sre-book/addressing-cascading-failures/) with
  the same arithmetic. A service that fails at 11,000 requests a second may have to go down to about 1,000 before it is well again.
  It also describes how retries in several layers multiply to 64 attempts. The chapter on [handling
  overload](https://sre.google/sre-book/handling-overload/) gives each client a retry budget of 10%, which keeps the growth to 1.1
  times.
* **AWS**: the Builders' Library explains [avoiding insurmountable queue
  backlogs](https://builder.aws.com/content/3EuRcgkTP1MI0c7zM8W6HL3WIqA/avoiding-insurmountable-queue-backlogs), [timeouts, retries
  and backoff with jitter](https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter)
  (three attempts in each of five layers make 243 times the load), and [caching
  challenges](https://builder.aws.com/content/3K9TeXp6strMiJ4vhakpRD7BQWO/caching-challenges-and-strategies), with the advice to
  test the load with the cache switched off.
* **Facebook**: [Fail at Scale](https://queue.acm.org/detail.cfm?id=2839461) describes two rules for waiting lines: a line that
  has not been empty for 100 ms may only hold work for 5 ms, and when there is a line, the newest is served first. Both are in
  example 7 in a simpler form.
* **Marc Brooker** wrote short posts about [metastability](https://brooker.co.za/blog/2021/05/24/metastable/) and about [caches
  with a happy and a sad loop](https://brooker.co.za/blog/2021/08/27/caches/). Loop two is the sad one.

## Trade-offs

| Choice | You get | You pay |
|---|---|---|
| run at 80 of 100 pages a second | the cheapest shop | the hidden capacity is 4.2. Any full stop of two seconds is the end of the day |
| run below the hidden capacity | it always comes back, without any code | a load below 4, or 20 times of everything for the same 80 pages a second, the database included |
| short line (0.5 s) | breaks all three loops, 6 s at most | 0.04% of the pages on an ordinary day |
| deadline passed on | the same, up to 38 s after the big shock | every service and every client has to do it. One that forgets is a hole |
| newest first | the fastest way back, 2 s | p99 of 1,054 ms and not 478 |
| retry budget 10% | loop one is broken, in 30 s | when one call in five fails, about half of them get no second try |
| no retries | loop one is broken, in 18 s | 1.83% of the pages fail on an ordinary day |
| longer time in the cache | five times the advertised capacity | the hidden capacity gains nothing, so the gap between the two grows. And older prices |
| twice of everything | a p99 of 244 ms | twice the bill, and stuck all the same |
| the guard, without fixes | 99.24% of the pages on the bad day, not 16.82% | a new system that can close the door, with alarms, keys and a drill of its own |
| the guard, on top of every fix | a net for what you do not know | nothing measurable on that day, in either direction |
| waiting 5 rounds before it acts | no false start | 294 more pages lost than with 1 round, when it was right |

## Back-of-the-envelope

* **Hidden capacity**: 25 queries a second / (3 attempts x 2 pages) = 4.2 pages a second.
* **Shortest stop that is enough**, 60 pages a second and three attempts: 60d + 60(d-1) > 100 calls, so d > 1.33 s. Measured: 1.4.
* **How long an old line takes**: 10 s at 80 pages a second leave 800 calls, 100 of them still in time. 700 / (100 - 80) = 35 s.
* **Pages inside**: a failing page stays for the whole 3 s. With N inside, N / 3 new ones come in each second, and that has to stay
  below 4.2: N < 12. A healthy page takes 0.09 s, so 80 pages a second need 7 places.
* **Warming**: 60% of 500 products with 60% of 25 queries a second: 300 / 15 = 20 s at most. In the drill six seconds were enough,
  because the popular ones come first.
* **Your own number in one minute**: peak load x attempts in the first layer x attempts in the second x 2 for reload. Compare it
  with what the workers can do, and with what the database can do with an empty cache. It has to be below both.

## Failure modes

| What goes wrong | What happens here | Test |
|---|---|---|
| the cause is gone, the shop is stuck | it stays down; the steps in the right order bring it back | `test_the_drill` |
| everybody back at once | it falls again within seconds | `test_the_drill` |
| the guard is down that day | the same steps by hand, through the operators' door. Here that door lives in the same process as the guard; in production it needs one of its own | `test_the_guard_is_dead_that_day_and_people_do_the_steps_by_hand` |
| the guard dies in the middle | the last limit stays, serving goes on | `test_a_guard_that_dies_leaves_its_last_limit_and_nobody_waits_for_it` |
| a second guard is there | it goes on from the saved step | `test_another_guard_goes_on_from_the_saved_step` |
| the first guard was only asleep | its orders are refused, term too low | `test_bug_guard_that_wakes_up_lifts_the_limit_of_another_one` |
| the notebook is down | no guard leads or acts, serving goes on. A person can still move each lever, empty and warm: the new term is then only in memory. A recovery that was running is not ended by that (`"ended_a_recovery": false`): when the notebook is back, the guard goes on with it and moves the levers again, so switch the guard off first. The button does nothing (`"began": false`), because no step can be written down | `test_a_notebook_that_is_down_lets_nobody_lead_or_write`, `test_a_person_can_move_a_lever_while_the_notebook_is_down` |
| a service does not answer the guard | it does nothing, and puts the levers again afterwards | `test_a_blind_guard_does_nothing_and_afterwards_puts_the_levers_again` |
| a service accepts the guard's call and never answers | the guard waits for a third of its lease, and is then `blind` | `test_a_service_that_accepts_and_never_answers_does_not_hold_the_guard` |
| the database dies during the recovery | the door stays nearly closed until it is back, then the recovery goes on | `test_the_database_dies_in_the_middle_of_the_recovery` |
| more people than it can serve | no recovery: this is no loop | `test_more_people_are_not_a_loop_and_reloads_are_not_people` |
| a line that will soon be gone | the guard waits | `test_a_line_that_will_soon_be_gone_is_left_alone` |
| too many let back in | fall back to the first limit, with the retries still off, and try again (example 9: a start with 50 pages a second fell back twice) | `test_when_it_was_too_much_the_guard_goes_back_to_the_first_limit`, `test_bug_after_a_fall_the_retries_are_back_for_one_round` |
| a person moves a lever during a recovery | the recovery ends, and the lever stays where they put it | `test_bug_the_guard_moves_back_what_a_person_has_moved` |
| warming with full force | it would be the next shock, so it goes a few at a time | `test_bug_warming_all_at_once_is_the_next_shock` |
| the price service restarts | everybody who waits is told; line and cache are empty, and rows for the old process are ignored | `test_a_restart_tells_everybody_and_empties_everything`, `test_bug_a_row_for_a_process_that_has_died_fills_the_new_cache` |
| the price service or the shop is gone | 503 `down` at once, and no silence | `test_a_price_service_that_is_gone_is_an_answer_too`, `test_a_shop_that_is_gone_is_an_answer_too` |
| a mistake in the code of one event | it is logged, and the clock goes on for everybody else | `test_bug_one_event_that_fails_stops_the_clock_of_everybody` |
| a client says nothing, or never stops | after ten silent seconds the connection is closed; of a body that is too large 64 KB are read | `test_a_client_that_says_nothing_does_not_hold_a_thread_for_ever`, `test_a_client_that_never_stops_is_read_only_for_a_while` |
| a price changes while queries are on their way | whoever asks after the change gets the new one | `test_after_a_new_price_nobody_sees_the_old_one` |

## Security

* **Who is it?** A login is signed (HMAC-SHA256), names the customer and their group, and ends. The name in a page and the discount
  come from the login, never from a header, a path or a shared answer
  (`test_bug_shared_fetch_carries_the_discount_of_the_first_customer`).
* **Four keys for four doors**: customers, operators, calls between services, orders of the guard. A stolen one opens only its own.
  They come from `LOGIN_KEY`, `ADMIN_KEY`, `HOP_KEY` and `CONTROL_KEY`, at least 32 characters each, or are made at the start. None
  is in the repository.
* **Calls between services** are signed for one receiver, one path and one body, and are refused after ten seconds. Within these
  ten seconds the same call could be sent again. A question would only read a price or a page once more. A repeated order of the
  guard would be worse: a limit that has been lifted could come back. So every order has a number that goes up within its term,
  and a service takes each number once (`test_bug_a_recorded_order_brings_the_old_limit_back`). That number, and the highest one
  seen, are in the memory of the processes. In production, give each new guard process a name of its own, so that it begins with a
  new term, and let a service that has just started refuse orders that were signed before. Between machines, use TLS as well: a
  signature hides nothing.
* **Time.** Logins and signatures count the seconds since the start of the process, because in this lesson a test moves the clock.
  With random keys that is safe. With keys from the environment, a login from an earlier run would be good again after a restart.
  In production, use the time of day.
* **Forged headers.** `X-Attempt`, `X-Deadline` and `X-Call` of a customer end at the gateway. Otherwise a script could give itself
  a hundred retries, and that is all it takes.
* **A customer who asks for missing products on purpose.** Each made-up number is a sure miss. That is the cheapest way to start
  loop two from outside. Three things stand against it: "there is no such product" is kept in the cache as well; a miss of this
  kind costs five tokens of the customer's limit and not one (8 of 60 reached the database in example 1); and made-up numbers are
  not counted as popular, so nobody can fill the warming list with them (`test_products_that_do_not_exist_cost_more`,
  `test_popularity_counts_only_products_that_exist_and_survives_a_flush`). Many accounts together can still do it. Then it is an
  attack, and the answer is a limit for new accounts and addresses in front of this gateway.
* **The levers are dangerous.** Whoever can set the limit can close the shop. So they have a door and a port of their own, two
  roles, and a log. Every `POST` of an operator is written down *before* it is carried out, also one that then fails
  (`/admin/audit`). The steps of the guard are in `/admin/log`. Looking is not written down. Whoever is turned away, with a bad
  login or without the role, is written down too, in a list of its own, so that a script cannot push out the line that matters
  (`test_bug_a_thousand_refused_orders_push_out_the_one_that_counted`). A viewer changes nothing.
* **The laboratory** (`/admin/lab/...`) breaks things on purpose. It is open in `make run`, `make run-all`, `make load-test` and
  the tests. Do not take it along.

## Going deeper: running it at scale

![Scaling: a table of 21 fixes, and of doing nothing, against five shocks, with the price of each on an ordinary day; advertised and hidden capacity for five hit ratios; a day of growing traffic with four alarms; one day with four small troubles for five versions of the shop; and the capacity plan at 1x, 10x and 100x](docs/scaling.png)

### 1. Scaling

* **Gateway and shop** keep only counters, limits and connections. With several of them, each gets its part of the limit. The guard
  divides it. When one starts or stops, divide again.
* **More price servers raise the advertised capacity and not the hidden one**, as long as the database is the limit behind them.
  This is the usual way in which a shop grows into the danger: every step makes the good day better.
* **More database** moves both. So does anything that makes a query unnecessary in the worst case, like a copy of all prices in
  each price server.
* **Many instances behind a load balancer** can be stuck one by one. An instance that is stuck answers fast if it refuses fast, and
  a balancer that looks for the shortest answer will send it more. Count *useful* answers when you choose.
* **Cut the shop into parts** ([cells](../cell-based-architecture/)). Each part can get stuck alone, and can be emptied and started
  alone, while the others serve.

### 2. Consistency

* **Prices are up to 30 seconds old**, by design. A price that is changed through this service is new for everybody who asks after
  the change: the entry is dropped with its version, a row that was read before is refused, and nobody joins a query that began
  before it (`test_bug_reader_joins_a_fetch_that_began_before_a_write`).
* **Old prices** (`serve_old`) are marked with `old_price: true`. For a page that is fine. For a checkout decide it with the people
  who sell.
* **The notebook** is the only state that has to be right. In this lesson it is an object in memory. In production, use a store
  with compare-and-set, in another failure domain than the shop. If it hangs on the same database, it is gone exactly when it is
  needed. With such a store, nobody gets a new term while it is down, a person included. Decide beforehand what they do then: for
  example a very high term that is typed by hand, and written down.
* **Emptying a line** throws away questions, never orders. Here a checkout only computes a total. Where work in the line has
  effects, mark what may be thrown away.

### 3. Failure handling

* **Every wait has an end, and the ends fit together**: 3 s for the page, 1 s for an attempt, 0.8 s for a query. An inner wait that
  is longer than the outer one is work for nobody, by design.
* **Refuse early, answer always.** Every page ends with one of eleven named results. A full line answers `busy` at once. Silence
  costs the caller a second, and then another attempt.
* **Fail static**: without a guard, the last limits stay. Without the notebook, no guard moves a lever. Neither stops a page.

### 4. Observability

Every page is one JSON line with request id, path, status, reason and time. The attempts of a page carry its number
(`r-000051.2`). `GET /metrics` has 24 metrics. These 20 say something about the loops; the others are `http_requests_total`,
`pages_inside`, `timeouts_total` and `old_prices_total`.

| Metric | What to look at |
|---|---|
| `capacity_pages{kind}` against the rate of `pages_offered_total` without `pages_again_total` and without `rate_limit` | **load above `hidden`: fragile.** The only early warning |
| `guard_state{state}` | `stuck` and `blind` |
| `pages_total{result}` | `ok` is the only useful one. `limited`, `full`, `busy`: refused quickly. `too_late`: given up, after 1 s when there is no retry and after 3 s at the latest |
| `work_done_total{station}` against `pages_total{result="ok"}` | busy and useless at the same time: that is a loop |
| `retries_total` / `attempts_total` | only what was really sent. Above a tenth, something is wrong. At two thirds, loop one is closed |
| `late_rows_total` | grows for a minute: loop two is closing |
| `waiting{station}` | divide by the rate of `work_done_total`: the wait in seconds. Compare it with the callers' patience |
| `cache_lookups_total{result}`, `cache_warm_share` | how much the database would have to do without the cache |
| `pages_again_total` | reloads. Remember the number after an outage: the guard has to be told |
| `gateway_limit`, `recovery_running` | a limit that is not -1 while no recovery runs: a person has set it, or has forgotten to open the door |
| `guard_seconds_since_look`, `guard_on` | above 10 s the guard is blind or gone. `guard_on` 0: it only looks, and nobody will begin a recovery |
| `breaker_state{state}`, `breaker_opened_total` | goes up again and again: the breaker holds a loop back and does not break it |
| `workers{station}` | is the cause still there? |
| `guard_term` | goes up often: guards that cannot hold their lease |

### 5. Load test

`make load-test` has two parts. **The first is a simulated day**, 3.8 million visits, with a peak of 80 pages a second at 19:00.
Half of the people press reload once. Four times something small goes wrong. Nobody helps. Each hour is simulated for its first
minute, and longer if the shop is not well by then; the rest of the hour is taken to be like its last half minute.

| Version | Useful pages | Minutes down | p50, p95, p99 | Attempts per page | Queries per useful page | Recoveries by the guard |
|---|---|---|---|---|---|---|
| as usually built | 637,828 of 3,792,595, 16.82% | 839.7 | 44, 253, 483 ms | 2.78 | 8.71 | 0 |
| with the usual fixes | 3,754,135 of 3,792,776, 98.98% | 7.1 | 47, 443, 1,418 ms | 0.69 | 0.27 | 0 |
| as usually built, with the guard | 3,763,914 of 3,792,592, 99.24% | 3.3 | 44, 264, 731 ms | 1.26 | 0.3 | 4 |
| with every fix | 3,788,076 of 3,792,551, 99.88% | 0.7 | 44, 339, 755 ms | 1.0 | 0.2 | 0 |
| with every fix and the guard | 3,789,463 of 3,792,623, 99.92% | 0.7 | 44, 344, 755 ms | 1.0 | 0.2 | 1 |

| Version | 10:00, a rolling restart | 13:00, somebody flushes the cache | 16:00, the database is slow for 30 s | 19:00, twice the people for 20 s |
|---|---|---|---|---|
| as usually built | 59.6 min | 60.0 min | 60.0 min | 60.0 min |
| with the usual fixes | 1.5 min | 2.8 min | 2.3 min | 0.4 min |
| as usually built, with the guard | 0.6 min | 0.6 min | 1.1 min | 0.9 min |
| with every fix | 0.1 min | 0.1 min | 0.0 min | 0.4 min |
| with every fix and the guard | 0.1 min | 0.1 min | 0.0 min | 0.4 min |

* **As usually built**, the rolling restart at ten ends the day. It is the first trouble, and the others do not matter any more.
  839.7 minutes are the fourteen hours until midnight. The p99 of 483 ms is the p99 of those who got a page: a stuck shop has
  excellent numbers for the few it serves. Never look at it alone.
* **The usual fixes** save the day: each trouble still costs half a minute to three minutes. **The guard alone**, on the shop
  without any fix, serves a little more and is down for half as long, with a recovery each time. **Every fix** needs nobody.
* **Every fix and the guard** is the same within a twentieth of a percent. The guard acted once, and it made no difference that can
  be seen. So the order of work is clear: **repair the loops first.** The guard is for the shop that cannot be repaired this year,
  and for the loop that nobody has found yet.
* The 97.8% that all of them have between two and three at night are not real. At five visits a second, two or three pages that are
  still on their way when the minute ends look like 2%.

**The second part is real**: gateway, shop, price service and operators on loopback ports, with every fix, eight customers at the
same time. In the middle, prices change and an operator closes the door for a moment. The run fails if one of the lines with `[ok]`
is not true. It does not check speed. From one run:

```text
Real HTTP run (gateway, shop, price service and operators on loopback ports)

pages of 8 customers at the same time   1,600
answers by status                       200: 1,589, 503: 11
refused by the operator's limit         11
retries, queries                        0, 833
on this machine (not checked)           p50 24.9 ms, p99 38.3 ms
[ok] every page has exactly one answer
[ok] only documented answers
[ok] nobody sees the page of somebody else, and every price is right
[ok] retries stay inside the budget
[ok] the database never runs more than its limit
[ok] some were served, and the limit refused some
```

### 6. Capacity planning

|  | 1x | 10x | 100x |
|---|---|---|---|
| Pages/s at the peak | 80 | 800 | 8,000 |
| Price workers | 4 | 40 | 400 |
| Queries at a time | 5 | 50 | 500 |
| Queries/s, healthy | 11.2 | 112 | 1,120 |
| Queries/s asked for when it is stuck | 480 | 4,800 | 48,000 |
| Advertised capacity | 100 | 1,000 | 10,000 |
| Hidden capacity, as usually built | 4.2 | 41.7 | 416.7 |
| Hidden capacity, with every fix | 100 | 1,000 | 10,000 |
| Pages inside, healthy | 7 | 72 | 720 |
| Pages inside, most that is safe | 25 | 250 | 2,500 |
| Products | 500 | 5,000 | 50,000 |
| Seconds to warm 60%, databases grow in step | 20 | 20 | 20 |
| Seconds to warm 60%, still one database | 20 | 200 | 2,000 |

Computed from the formulas for the shop as usually built, a hit ratio of 86%, and people who reload once. "Most that is safe"
counts without reloads; with them it is half.

**1x to 10x.** Everything grows in step, and so does the danger: it is always the same 4% of the advertised capacity. What does not
grow in step is what people do by hand. With 40 price servers, somebody restarts one of them every hour. Triggers become ordinary.

**10x to 100x.** Three things change:

* **Warming.** 60% of 50,000 products from one database take 33 minutes. The database has to be split, or the cache has to survive a
  restart, or each new server gets its cache from a neighbour.
* **The queries of the stuck state**: 48,000 a second are asked for, and 2,500 can be done. No database is bought for that. At this
  size the loops have to be broken by the design, and the guard is only the last net.
* **One guard for everything** is one mistake for everything. Give each cell its own, with a budget for how many may act at once.

**Smaller is worse.** The same shop at a fraction of its size, with a load of 60% of its capacity (72% at 0.6x, because
there are only whole workers), reloads, and nothing that goes wrong:

| Size of the shop | Pages/s | Fell over by itself within ten minutes |
|---|---|---|
| 0.2x | 12 | 6 of 6 times |
| 0.6x | 36 | 0 of 6 times |
| 1.0x | 60 | 0 of 6 times |

With one query at a time, two misses at the same time are already a line. Chance alone was a big enough trigger, every time. Small
instances are closer to the edge than large ones with the same average.

**Limits: what the simple formulas leave out**

| Left out | What it does |
|---|---|
| chance | near the danger point the measured value is 2 to 15% lower |
| everything that only happens on bad days: reloads, health checks that restart servers, scaling out, long logs | the estimate is too high, by whatever factor nobody has told it |
| work that gets slower under load | divide by that factor as well (example 4) |
| several databases, pools and locks behind one service | each has a hidden capacity of its own. The smallest counts |
| the popularity of products | a flush of half the cache is harmless if the popular half stays |
| the shape of the trigger | one and two seconds of full stop are not the same as ten seconds of slowness with the same area |
| loops that are not in the drawing | there are more than three kinds. Memory and garbage collection, connections that are opened again, and failover are well known ones |

## Running it in production

### Where it would run

![Deployment on AWS: customers ask Route 53 for the address and reach an Application Load Balancer with AWS WAF; gateway, shop and price tasks run on ECS Fargate in three zones and call each other through Service Connect; price tasks ask ElastiCache, and after a miss RDS PostgreSQL through RDS Proxy, each with a copy in another zone; two guard tasks and two tasks of the admin API reach every task and keep the notebook in DynamoDB; operators come in only through a VPN; all tasks use private endpoints for their images, keys and logs; pipeline, images and their layers, keys, logs, metrics and alerts are services of the region; a table lists eight AWS settings that matter for the loops](docs/deployment.png)

**The lesson has not been deployed. This is how it would run.** Each of the three services becomes an ECS service of its own with
a task in every zone; [gateway.py](metastable/gateway.py), [shop_service.py](metastable/shop_service.py) and
[price_service.py](metastable/price_service.py) keep their work. `Database` becomes [RDS for PostgreSQL with a
standby](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.MultiAZSingleStandby.html), and its limit of five queries
the limit of RDS Proxy. That one is not a number of queries: it is a [percentage of the connections that the database
allows](https://docs.aws.amazon.com/AmazonRDS/latest/APIReference/API_ConnectionPoolConfiguration.html), 100 if you say nothing.
`Notebook` becomes one DynamoDB item, and "only if the term is still mine" a [conditional
write](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/WorkingWithItems.html). The four keys come from Secrets
Manager [when a container
starts](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/secrets-envvar-secrets-manager.html). The network has no way
to the internet, only endpoints: one for each service of the region that the tasks use, and one for Amazon S3, [from which the
layers of every image come](https://docs.aws.amazon.com/AmazonECR/latest/userguide/vpc-endpoints.html). AWS WAF is the [limit for
each address](https://docs.aws.amazon.com/waf/latest/developerguide/waf-rule-statement-type-rate-based-request-limiting.html) that
[Security](#security) asks for.

**The cache moves out of the price service, into ElastiCache.** In the memory of each task, a release or one more task would begin
with an empty cache, and three tasks would load every price three times. A shared cache survives both, one row fills it for all,
and warming is done once. For loop two this takes away a trigger and not the loop: the database still cannot answer without a
cache, so the hidden capacity stays where it is, and when the shared cache is lost, it is lost for everybody at once. Its copy in
another zone helps, but it [lags a little](https://docs.aws.amazon.com/AmazonElastiCache/latest/dg/AutoFailover.html).

**The operators' door is a service of its own**, two small tasks that only the VPN reaches. In the lesson
[admin.py](metastable/admin.py) lives in the process of the guard. There it would die with it, on the very day on which people
need it. It gives its orders to the tasks itself, as here, takes its terms from the same notebook, and writes the first step of a
recovery there, so that a guard goes on with it.

What else the code would need: `/health` and `/metrics` in every service, not only in the gateway; guards and operators' tasks
that find every task by [service discovery](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-discovery.html),
ask each one and give each gateway its part of the limit; the switch `guard/off`, the audit and the log of the steps outside the
memory of one process; a judge of its own in the operators' tasks, for the status and for the first limit; and a term of its own
for a price change, which here borrows the term of the guard: with order numbers counted in two processes, the services would
refuse it as an old one.

Eight settings of AWS that matter for the loops. The picture has the same numbers:

| | Setting | By default | Here |
|---|---|---|---|
| 1 | [idle timeout of the load balancer](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/edit-load-balancer-attributes.html) | 60 s without a byte | harmless as long as the gateway itself ends each page after 3 s |
| 2 | [Service Connect](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-connect-concepts-deploy.html) | retries a failed connection 2 times, waits 15 s for an answer | a hidden second layer of retries, for loop one: count it. Wait 3 s and 1 s |
| 3 | [health check of a container](https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_HealthCheck.html) | none. One that you add has 5 s, 3 tries, 30 s apart; then the task is stopped and replaced | a check that waits in the line would kill busy tasks. `/health` asks nobody |
| 4 | [health check of the load balancer](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/target-group-health-checks.html) | 5 s, 2 failures in a row, 30 s apart; then the gateway task counts as unhealthy | the same `/health`. Fewer gateways for the same people would be a trigger |
| 5 | [Application Auto Scaling](https://docs.aws.amazon.com/autoscaling/application/userguide/services-that-can-integrate-ecs.html) | nothing, until you set it up. Then it adds tasks up to your maximum | a stuck shop has busy workers, so it adds price servers. Three times as many were still too few in example 9, and all of them ask the same database. Set the maximum by the database |
| 6 | [RDS Proxy](https://docs.aws.amazon.com/AmazonRDS/latest/APIReference/API_ConnectionPoolConfiguration.html) | 120 s for a free connection | a line far longer than the 0.8 s of the price service, which is loop two. The setting takes whole seconds, and 1 s is still too long: see below |
| 7 | [failover of the database](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.MultiAZ.Failover.html) | 60 to 120 s | the longest trigger on this page. Old prices for that time, and then the guard |
| 8 | [retries of the SDK](https://docs.aws.amazon.com/boto3/latest/guide/retries.html) | 4 attempts for DynamoDB | no loop, since no page calls AWS. For the guard, all of them have to fit into its lease |

**Number 6 needs code as well.** The row "the same, 1 s at the database" of example 7 is this case: with an age limit of one
second in front of the database, both cold caches stay down, with 7% and 39% served. Whoever waits there for more than 0.6 seconds
gets the row too late, because the query itself takes 0.2 of the 0.8. So set 1 s at the proxy as a last net, and let the price
service itself give up after half a second of waiting for a connection. That is the row "short line, half a second", which is back
after 5 s and 1 s.

### Operating it

**Measure** the hidden capacity, do not only compute it: every quarter, and after each change of a timeout, a retry count, a cache
or a client. The small test of example 8 is a safe way. Write the result beside the advertised capacity, on the same slide.

**Alerts, and who they wake up.** The conditions are PromQL, for a `/metrics` that is read every five seconds:

| Alert | When | Wakes somebody up? |
|---|---|---|
| Stuck, and nobody acts | `max(guard_state{state="stuck"}) == 1 and (max(guard_on) == 0 or max(recovery_running) == 0)` for 10 s | yes, at once |
| Fragile | the load, `sum(rate(pages_offered_total[5m])) - sum(rate(pages_again_total[5m])) - sum(rate(pages_total{result="rate_limit"}[5m]))`, is `> min(capacity_pages{kind="hidden"})` for 15 minutes | in the morning. If it is every day, it is a project and not an alert |
| Fragile, and somebody is about to do something | the same, when a release, a restart or a flush is asked for | nobody. The release waits until the load is lower |
| The door is not open | `max(gateway_limit) > 0 and (max(recovery_running) == 0 or max(guard_on) == 0)` for a minute | yes |
| The guard is blind or gone | `max(guard_seconds_since_look) > 10 or absent(guard_seconds_since_look)` | yes. The next trouble has no net |
| The guard is switched off | `max(guard_on) == 0` for an hour | in the morning. Somebody has forgotten to switch it on again |
| Late rows | `sum(rate(late_rows_total[1m])) > 0` for a minute | yes: this is the first half of loop two |
| Many retries | `sum(rate(retries_total[5m])) / sum(rate(attempts_total[5m])) > 0.1` for 5 minutes | in the morning |

The load leaves out what the guard leaves out as well: reloads, and what is above the limit of one customer. For the release that
waits, [CodePipeline](https://docs.aws.amazon.com/codepipeline/latest/userguide/stage-conditions.html) can check a condition
before a stage begins. That check, a small function that asks Prometheus, is not in the picture.

**Runbook: the cause is gone and it is still down**

1. **Is the cause really gone?** `GET /admin/status`. `cause_still_there`: workers are missing or slow, and
   `workers{station}` on `/metrics` shows where some are missing. Repair that first.
   `too_much_load`: limit near the advertised capacity, and add servers. `draining`: wait. Only `stuck` needs the rest of this
   list.
2. **Do not** restart everything, flush the cache, or add price servers. Stop whoever is about to.
3. **The button.** `POST /admin/guard/on`, then `POST /admin/recover`: the guard does steps 5 to 10. With the guard off, the button
   only closes the door, and nobody goes on.
4. **By hand**, if the guard is dead or you do not trust it: first `POST /admin/guard/off`. Otherwise it may begin a recovery of
   its own while you work. Then one step after the other. An order for the limit or the retries ends a recovery that is running,
   and the guard rests for a minute. `empty` and `warm` do not end it: a guard that is on goes on a few seconds later.
5. **Cut.** `POST /admin/levers` `{"limit": 2.5}`, 60% of the hidden capacity. If you do not know it, take 2% of the advertised
   one. This hurts, and it hurts people who get nothing anyway. Tell support.
6. **Retries off**: `POST /admin/levers` `{"retries": false}`, and in every other layer that you control. For clients of others,
   answer 503 with a `Retry-After`.
7. **Empty** the lines: `POST /admin/empty`. In a system without that button: restart the service with the line, one time, with the
   door closed. Then **look**: is the line at the database 0, and do the few pages succeed? If not, something is still broken. Back
   to 1.
8. **Warm** the cache if everybody will come back fast: `POST /admin/warm` `{"popular": 300, "lanes": 3}`.
9. **Raise** by a tenth of the advertised capacity every few seconds, `{"limit": 12.5}`, then `{"limit": 22.5}`, and only while
   nine of ten pages are good. If it falls: back to 5, and raise half as fast. Do not negotiate with it.
10. **Watch** for at least one lifetime of the cache with everybody back. Then lift the limit, `{"limit": null}`, and *last* switch
    the retries on again, `{"retries": true}`. Then `POST /admin/guard/on`.
11. **Afterwards**: what was the trigger, and which loop was closed? The trigger was the smaller problem. Write down how many
    people pressed reload (`pages_again_total`) and tell the guard.

**Practising it.** A recovery that nobody has practised takes hours. Begin on a copy with invented customers (`make run`, then
`/admin/lab/shock`, as in [How to run](#how-to-run)). Then one instance in production, out of the load balancer and with recorded
traffic. Then one instance with real customers, at a quiet hour, with one hand on the lever, in the way of the small test: a stop
of two seconds and not more. Never begin with the whole fleet, never take more than this one instance above the hidden capacity,
and never do it without somebody who can stop it. Let everybody who is on call press the button once.

**Before you raise a hit ratio or a retry count**, or lower a number of servers:

1. Compute both capacities before and after. A better hit ratio changes the first one only.
2. Is the load above the hidden one? Then you are about to rely on something that is empty after each restart.
3. How long does the cache need to fill from nothing, and who has tried?
4. A second retry somewhere multiplies with all others. Who retries above and below? Which layer is the only one that should?
5. Test the load with the cache switched off, on purpose, before somebody does it by accident.
6. Raise it for one part of the customers, and measure the hidden capacity there.

**Who may pull which lever**

| Lever | Who | Without asking? |
|---|---|---|
| look at the status, the steps and the log | everybody on call, viewers | yes |
| begin a recovery when the state is `stuck` | on call, or the guard | yes. Waiting for a manager costs 60 pages a second |
| set or lift a limit by hand | operator | yes, and a second person looks |
| empty a line that holds orders | the owner of these orders | no |
| switch the guard off | operator | yes, always. It has to be written down who switches it on again |
| change the numbers of the plan (first limit, patience, speed) | the team that owns the guard, in a release | no |
| laboratory | nobody in production | |

**Rolling out a guard**: let it look for a month and act never (`guard/off`; it still judges). Its log does not help then, because
it holds only steps and levers moved by hand. Compare the history of `guard_state` with what happened. When it has said `stuck` in
every outage that needed it and in no peak, let it act on one part of the shop.

## API

Customers and operators use `Authorization: Bearer <login>`, with different logins and different ports. The samples come from the
running server.

| Door | Request | What it does |
|---|---|---|
| shop | `GET /products/{id}` | a page with the customer's own price |
| shop | `POST /products/{id}/checkout` `{"quantity"}` | the total for 1 to 20 pieces. Checkouts come in when others no longer do |
| shop | `GET /health`, `GET /metrics` | without a login. `/metrics` belongs on an internal network |
| admin, viewer | `GET /admin/status`, `/admin/log`, `/admin/audit` | state, both capacities, load; the steps of the guard; every order, and who was turned away |
| admin, operator | `POST /admin/recover` | begin the recovery: close the door. The guard goes on with it if it is switched on |
| admin, operator | `POST /admin/levers` `{"limit","retries"}` | set the limit (null for none), the retries, or both by hand. What is not named stays as it is. A running recovery ends, and the rest is up to you |
| admin, operator | `POST /admin/empty`, `POST /admin/warm` `{"popular","lanes"}` | the other two steps by hand |
| admin, operator | `POST /admin/guard/on`, `/admin/guard/off` | may it act? It always looks |
| admin, operator | `POST /admin/products/{id}` `{"price_cents"}` | a new price |
| lab | `POST /admin/lab/shock` `{"seconds","depth","flush","where"}`, `POST /admin/lab/people` `{"per_second"}` | breaks something, `where` is `price` (if you say nothing), `database` or `both`; sets how many invented people come, 200 at most. A new shock takes the place of the one before it at the same workers; with `depth` 0 and a `flush` it only empties the cache |

```text
GET /products/p-007                                                                     (noor)
200   {"product": "p-007", "customer": "noor", "price_cents": 1049, "stock": 27, "old_price": false}

POST /products/p-007/checkout   {"quantity": 3}                                         (mia, a member)
200   {"product": "p-007", "customer": "mia", "price_cents": 944, "stock": 27, "old_price": false,
       "quantity": 3, "total_cents": 2832}

GET /admin/status                                                                       (vera, viewer)
200   {"state": "fragile", "meaning": "pages come out well, but one shock would be enough to keep it down",
       "guard": "off", "in_charge": "guard-1", "term": 1, "advertised": 50.0, "hidden": 2.5, "load": 28.3,
       "recovery": {"step": "idle", "since": 0.0, "began": 0.0, "limit": null, "base": 0.0, "falls": 0, "reason": ""}}

POST /admin/lab/shock   {"seconds": 5}                                                  (oscar, operator)
200   {"where": "price", "depth": 1.0, "seconds": 5, "flush": 0.0}

GET /products/p-007     (twenty seconds later; nothing is broken any more)              (noor)
503   Retry-After: 2
      {"error": "busy"}

POST /admin/recover                                                                     (oscar, operator)
200   {"began": true, "goes_on_by_itself": false}

POST /admin/levers      {"limit": 1}                                                    (vera, viewer)
403   {"error": "role", "message": "this needs the role operator"}
```

Every error is JSON with one word in `error`, and sometimes a sentence in `message`. With 429 and 503 on a page comes a
`Retry-After`, only not with `closing`.

| Status | Words, for customers | More of them, for operators |
|---|---|---|
| 400 | `bad_request` | the same. `message` says what is wrong |
| 401 | `login` (none, not ours, or for a group that the shop does not have), `login_expired` | the same two |
| 403 | | `role` |
| 404 | `no_such_product`, `no_such_page` | the same two |
| 409 | | `already_recovering`; `not_ready` (the guard has not looked yet); `stale_term` (somebody else has taken over) |
| 411, 413 | `length_required` (a body in chunks), `body_too_large` (above 4 KB, or a length that is no number) | the same two |
| 429 | `rate_limit` (this customer) | |
| 500 | `internal` (a mistake in the code; it is in the log) | the same |
| 501 | `not_supported` (a method other than `GET` and `POST`) | the same |
| 503 | `limited` (the limit of the guard), `full` (no room), `busy` (a line is full), `breaker_open`, `down`, `database`, `dropped`; `closing` (the server stops) | `unreachable` (a service does not answer); `closing` |
| 504 | `too_late` | |

A request that is no HTTP gets 400, 414, 431 or 505, each with `bad_request`. So does, with 400, one with a malformed header line
or with two different lengths: read on, and a checkout of three pieces could become a checkout of one. Between the services there are also 401 `unsigned`
and `old_signature`, and 409 `stale_term` for an order that has been there before.

## How to run

Python 3.12. Nothing to install for the service; the tests need `pytest`, the coverage `pytest-cov`. From this folder:

```bash
make test        # unit, integration (real HTTP on free ports) and regression tests
make examples    # every worked example, with its checks (75 to 80 s with four processors)
make run         # the shop on 127.0.0.1:18159 (Ctrl-C stops it)
make run-all     # the examples, then a smoke check against the server on 127.0.0.1:18159
make load-test   # the simulated day and the capacity plan, then a short real HTTP run
make golden      # regenerate tests/regression/golden/*.json after an intended change
make coverage    # line coverage of all suites
```

`make run` is a shop of half the size, as usually built, with 25 invented visits a second and the guard switched off. Knock it over
and get it back, in another terminal:

```bash
. .run/env           # SHOP, ADMIN; MIA, NOOR; VIEWER, OPERATOR
page() { curl -s -w '   %{http_code} %{time_total}s\n' -H "Authorization: Bearer $1" "$SHOP/products/$2"; }
look() { curl -s -H "Authorization: Bearer $VIEWER" "$ADMIN/status"; echo; }
order() { curl -s -X POST -H "Authorization: Bearer $OPERATOR" -d "${2:-}" "$ADMIN/$1"; echo; }

page $NOOR p-007; page $MIA p-007        # the same product, two prices
look                                     # fragile: 25 people a second, and 2.5 would be safe
order lab/shock '{"seconds": 5}'         # the price servers stop for five seconds
sleep 25; look                           # stuck, and nothing is broken
page $NOOR p-007                         # 503 or 504

order recover                            # close the door and begin
order guard/on                           # let the guard do the rest
sleep 45; look; page $NOOR p-007         # everybody is back

sleep 60                                 # after a recovery the guard rests for a minute
order lab/shock '{"seconds": 5}'         # again
sleep 60; look                           # the guard has done it alone

order lab/people '{"per_second": 1.5}'    # below the hidden capacity
order lab/shock '{"seconds": 5}'
sleep 15; look                           # back by itself, no recovery. With so few people it says healthy, fragile or quiet in turn
```

`SHOP=full make run` starts the version with every fix: try to keep that one down. `.run/env` holds logins, can be read only by
you, and is worth nothing once the process has ended, unless you gave the keys yourself (see [Security](#security)).

## Tests

`make test` runs 402 tests. No test depends on how fast the machine is. There is no pause followed by a check: the clock of the
shop is moved by the test, also over real HTTP, and where a test uses the real clock it waits for a state and not for a time.

* **Unit** ([tests/unit](tests/unit/), 257): each part with its edges: lines and their rules, the cache, fetches that are shared or
  late, retries and budgets, signatures, every state of the judge, every step of the guard, the formulas.
* **Integration** ([tests/integration](tests/integration/), 75): most of them over HTTP. `test_server.py` and `test_service.py`
  knock on the running servers. `test_drill.py` is the failure test: it brings the shop into the stuck state, removes the cause,
  proves that it stays down, does the wrong order and proves that it falls again, and then the right one. Also with a dead guard,
  with a second guard, and with a database that dies halfway. `test_histories.py` plays random histories, with function calls
  between the services: random settings, loads, shocks, price changes, guards that die or sleep. After each one, every request has
  ended exactly once, the database never ran more than its limit, no retry was above the budget, no page had another customer's
  price or an outdated one, and the guard's steps have ended. With every fix on, the shop was always well again within 60 seconds.
* **Regression** ([tests/regression](tests/regression/), 70): every example against its golden file, the tables, the sample and
  the test names on this page, and named bugs, most of them found while this was built:
  `test_bug_age_limit_of_the_database_line_taken_from_another_service`, `test_bug_reader_joins_a_fetch_that_began_before_a_write`,
  `test_bug_shared_fetch_carries_the_discount_of_the_first_customer`, `test_bug_warming_all_at_once_is_the_next_shock`,
  `test_bug_lines_emptied_while_the_retries_go_on_are_full_again_at_once`,
  `test_bug_reloads_counted_as_people_make_a_stuck_shop_look_busy`, `test_bug_a_shop_that_never_came_up_was_too_much_load`,
  `test_bug_full_retry_budget_at_the_start_is_a_storm_of_its_own`, `test_bug_ten_deposits_of_a_tenth_are_a_little_less_than_one`,
  `test_bug_breaker_closed_by_a_call_from_before_it_opened`, `test_bug_late_answer_during_the_pause_counts_for_the_next_attempt`,
  `test_bug_guard_that_wakes_up_lifts_the_limit_of_another_one`, `test_bug_a_recorded_order_brings_the_old_limit_back`,
  `test_bug_step_done_before_it_is_written_down`, `test_bug_recovery_judged_by_a_single_page`,
  `test_bug_a_slow_drain_is_called_stuck`, `test_bug_an_empty_line_behind_an_open_breaker_is_called_stuck`,
  `test_bug_the_truth_is_measured_without_the_backup`, `test_bug_an_order_for_one_lever_moves_the_other_one`,
  `test_bug_a_recovery_that_nobody_went_on_with_closes_the_door_weeks_later`,
  `test_bug_the_guard_moves_back_what_a_person_has_moved`, `test_bug_a_thousand_refused_orders_push_out_the_one_that_counted`,
  `test_bug_what_the_guard_saw_before_it_was_blind_counts_as_proof`, `test_bug_the_second_guard_knows_nothing_of_the_rest`,
  `test_bug_after_a_fall_the_retries_are_back_for_one_round`, `test_bug_one_script_that_is_refused_all_day_stops_every_recovery`,
  `test_bug_a_good_cache_is_taken_for_one_that_never_goes_cold`, `test_bug_the_same_order_twice_lets_more_people_in`,
  `test_bug_warming_asks_twice_for_what_is_on_its_way`, `test_bug_a_page_that_the_breaker_refuses_pays_for_a_retry`,
  `test_bug_a_row_for_a_process_that_has_died_fills_the_new_cache`, `test_bug_a_process_that_dies_answers_with_old_prices`,
  `test_bug_workers_that_have_become_slower_look_idle`, `test_bug_whoever_comes_back_on_time_is_refused_again`,
  `test_bug_everybody_who_ever_came_stays_in_the_memory`, `test_bug_one_event_that_fails_stops_the_clock_of_everybody`,
  `test_bug_a_counter_above_a_million_stands_still`.

A property test can be blind. `test_the_histories_notice_a_fetch_that_is_joined_after_a_write` and
`test_the_histories_notice_that_the_usual_shop_does_not_come_back` take a repair away and expect histories to fail.

## Common mistakes

* **Looking for the cause.** In this kind of outage it has gone. Look for the loop.
* **Timeouts that do not fit together.** An inner one that is longer than the outer one produces work for nobody all day long.
* **Throwing late rows away.** The query is paid for. Put it into the cache.
* **Being proud of the hit ratio**, and alarms on errors, CPU and latency only. Ask what happens at 0%, while all is still fine.
* **A guard that acts on errors.** In a peak it closes the door to people who could have been served.
* **A guard with one instance and no alarm on its death.** The door stays where it left it.

## Further reading

The pages under [Real-world examples](#real-world-examples), the lessons named at the [top](#metastable-failures-python), and
[auto-scaling](../auto-scaling/) (which does not help here, and can be the trigger), [latency percentiles and capacity
planning](../latency-percentiles-capacity-planning/) (the advertised capacity) and [cell-based
architecture](../cell-based-architecture/) (so that only a part gets stuck). Next lesson here:
[model-serving capacity](../model-serving-capacity/README.md), where the servers are few and slow to start.

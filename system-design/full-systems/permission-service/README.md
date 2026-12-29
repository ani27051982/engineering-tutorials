# Permission service (Go)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--system-design-full-systems-permission-service.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Author: Animesh Kumar Dubey

Every time somebody opens a document, one question has to be answered first: can this user open
this? The answer hides behind a chain. Bob is in the backend group, backend is part of engineering,
engineering may view a folder, the folder holds another folder, and the document lies in that one.
The question comes thousands of times a second, for every item in every list and every search
result, and nobody wants to wait for it. So the answers are cached, and copied to every region.

Then Alice removes Bob, and writes something into the document that Bob must not read. If one cache
somewhere still says yes, Bob reads it.

This lesson builds the whole service, in the style of Google's Zanzibar: the data model and its rule
language, the check that walks the rules, an answer cache that never needs a delete, an index for
nested groups, a lock table for busy moments, a circuit breaker, copies of the store in three
regions, and a gateway in front. One small signed string, the freshness token, ties it together: an
answer is never older than the content it protects. A second rule is just as strict: an error is
never a yes.

There is no basic version of this system elsewhere in the repo. It uses ideas from several lessons
and does not teach them again: [API gateway](../../patterns/api-gateway/) (the edge), [circuit
breaker](../../patterns/circuit-breaker/), [consistent hashing](../../consistent-hashing/) (which
server caches what), [stampede protection](../../caching-layers/stampede-protection/) (many
requests, one read), [cross-region cache](../../caching-layers/cross-region-cache/) (replication lag
and tokens) and [change-log invalidation](../../caching-layers/change-log-invalidation/) (following
the commit log).

**How this differs from its neighbours.**

* [Cross-region cache](../../caching-layers/cross-region-cache/) uses tokens for plain values: one
  key, one version. Here one answer is put together from many tuples and groups, and all of them
  must come from the same version.
* [Change-log invalidation](../../caching-layers/change-log-invalidation/) deletes cache keys when a
  row changes. Here every answer carries the version that it belongs to, so nothing is ever deleted.
  The log feeds the group index instead.
* [API gateway](../../patterns/api-gateway/) is about the edge itself. Here the gateway is one
  layer, and it decides which *app* may call. The service behind it decides which *person* may open
  what.
* [Auth in the NestJS lessons](../../../frontend/nestjs/v11/src/auth/) shows how one web app checks
  a login. That answers "who are you?". This service answers "what may you do?", for many apps at
  once. The repo has no other lesson on authorization by relations.

**What is real and what is simulated.** Real code: the rule language, the evaluator, the cache, the
lock table, the index, the breaker, the hedged reads, the tokens and signatures, the rate limit, and
the HTTP hops from the gateway to the check servers and the write server, over loopback ports.
Simulated: the store and its replicas are maps in one process, replication lag is a number you
choose, and the distance between regions is a wait. The index and the replicas are called as
functions, where a real system would have one more network hop. The simulations drive the same code
on a virtual clock.

## The problem

1. **The chain is long.** One check for one document looks at the document, its folders, and every
   group on the way. Without a cache and an index, a check in the load simulation below needs 55
   tuple queries.
2. **A cached yes outlives the permission.** This is the *new enemy* problem, and it has two forms.
   (a) Bob is removed from the document, then new text is written. An old permission meets new
   content. (b) Bob is removed from the folder, then a new document is moved into it. An old answer
   about the folder is combined with a new fact about the document.
3. **Regions are behind.** A copy in another region learns about the removal a second or two later.
   In that time it still lets Bob in.
4. **Everybody asks at once.** A message to all of engineering, and thousands of checks look at the
   same group in the same second.
5. **The store fails.** Then the service has to choose between "let them in" and "keep them out",
   and only one of the two is safe.

## When to use it, and when not to

Use a service like this when:

* several apps share the same people, groups and folders, and a removal must count in all of them;
* permissions nest: groups in groups, folders in folders;
* you need to answer "who can open this, and why?" for an audit;
* reads are far more frequent than changes of permissions.

Do not use it, or use less of it, when:

* one app with a few roles is enough. A `role` column and a check in the code are easier to
  understand and to test;
* permissions depend mostly on attributes of the request (time of day, amount, address). A policy
  engine fits better;
* you have one region and a small store. Read the tables in the same transaction as the content;
  then there is nothing to go stale;
* you cannot change the apps. Without the token stored next to the content, form (a) of the problem
  stays open.

### Requirements

Functional:

* `check`: does this user have this relation to this object, at least as new as this token? With
  reasons, for apps that may see them.
* `content-check`: the same at the newest version of all, with the token to store next to new
  content.
* `write` tuples, all or nothing, with preconditions; `read` them; `expand` a relation into its
  tree; `watch` changes in order.
* A schema with computed relations, unions, intersections and exclusions, checked when it is loaded.

Non-functional (measured in this lesson):

| requirement | target | where |
|---|---|---|
| a removed person never opens newer content | 0 cases, in every region | `TestRemovedUserCannotOpenNewContentInAnyRegion`, load simulation |
| an error is never a yes | 0 cases | `TestAnErrorIsNeverAnAnswer`, outage example |
| speed | p50 of about 3 ms, p95 below 20 ms | load simulation |
| load on the store | below 6 tuple queries per check | load simulation |
| work per check | bounded: 25 levels of rules and walked groups, 10,000 questions, then a clear error | `TestLimits` |
| store outage | known answers go on, the rest is refused at once | outage example |

## Architecture

![Permission service architecture: the docs, directory and search apps call the API gateway, which checks size, login, rate and rights and signs the call; a hash ring picks the check server; in each of three regions a check server picks the version, looks into the answer cache, and otherwise the evaluator follows the rules with the group index and, through the lock table and the circuit breaker, two replicas; writes go to the write server and the main store in the main region, whose change log feeds the replicas and the index; every decision goes to the decision log](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`full_systems_permission_service.py`](../../tools/diagrams/full_systems_permission_service.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [scaling](docs/scaling.svg)). Every measured number in the algorithms and scaling images is read from the golden files; the versions in panel 2 of the algorithms image are an example.*

```mermaid
flowchart LR
    A[Apps<br/>keep a token with each content] -->|login token| G[API gateway<br/>login, rights, rate, ring]
    subgraph R["each region"]
        S[Check server<br/>pick a version] <--> C[(Answer cache)]
        S --> E[Evaluator]
        E <--> I[(Group index)]
        E --> L[Lock table] --> B[Circuit breaker] --> P[(2 replicas)]
    end
    subgraph M["main region"]
        W[Write server] --> D[(Main store)] --> O[Change log]
    end
    G -->|signed HTTP| S
    G -->|signed HTTP| W
    O -.->|lag| P
    O -.->|lag| I
    S -.-> K[Decision log]
```

A removal, new content, and the next visit:

```mermaid
sequenceDiagram
    participant Al as Alice's app
    participant G as Gateway
    participant M as us-east
    participant A as ap-south
    Al->>G: write: remove bob
    G->>M: commit, version 42
    Al->>G: content-check: may alice edit?
    G->>M: evaluate at the newest version, 42
    M-->>Al: yes, token(42)
    Note over Al: saves the new text and token(42) together
    Al->>G: bob opens it in ap-south, token(42)
    G->>A: check, at least version 42
    A-->>G: this region is at 41
    G->>M: the same check in the main region
    M-->>G: at version 42: no
    G-->>Al: allowed: false
```

### The data model

Everything is a relation tuple, `object#relation@subject`:

| Tuple | Meaning |
|---|---|
| `doc:roadmap#owner@user:alice` | Alice owns the document |
| `folder:company#viewer@group:eng#member` | every member of the group may view the folder |
| `group:eng#member@group:backend#member` | every member of backend is a member of eng |
| `doc:roadmap#parent@folder:plans` | the document lies in the folder |

Who may *view* is not stored. The schema computes it:

```text
// Users have no relations of their own.
type user

type group {
  member: user | group#member
}

type folder {
  parent: folder
  owner:  user
  editor: user | group#member = this | owner | parent->editor
  viewer: user | group#member = this | parent->viewer | editor
}

type doc {
  parent: folder
  owner:  user
  editor: user | group#member = this | owner | parent->editor
  banned: user | group#member
  viewer: user | group#member = (this | parent->viewer | editor) - banned
}
```

`this` means the stored tuples, a name is another relation of the same object (a *computed
userset*), and `parent->viewer` follows the link and asks there (*tuple to userset*). `|`, `&` and
`-` are union, intersection and exclusion. Mixing them needs parentheses, because nobody should have
to remember which one binds tighter in a rule that decides who gets in.

The order in a union matters for speed only. `parent->viewer` stands before `editor` because asking
a folder for its viewers reads its editors in the same round trip.

`ParseSchema` refuses a schema with a mistake in it: unknown types and relations, `a = b` with `b =
a`, an arrow over something that is not a plain link, an exclusion without a base, and an exclusion
that depends on itself. The last one has a reason. A group that contains itself is harmless as long
as more tuples can only mean more access: the repeated question counts as no. "Everybody except
those who can view it" has no such answer.

### Where things are

| File | What it holds |
|---|---|
| [model.go](model.go), [schema.go](schema.go) | tuples and their text form; the rule language and its validation |
| [tuples.go](tuples.go), [main_store.go](main_store.go) | tuples in all versions; commits, preconditions, the change log |
| [replica.go](replica.go), [gate.go](gate.go) | regions and their copies; the simulated delays and faults |
| [index.go](index.go) | the group index |
| [cache.go](cache.go), [lock_table.go](lock_table.go) | the answer cache; one read for many requests |
| [breaker.go](breaker.go), [store_client.go](store_client.go) | the circuit breaker; which copy answers, waiting, the second request |
| [evaluator.go](evaluator.go) | the rules, the walk through groups, the tree |
| [check_server.go](check_server.go), [write_server.go](write_server.go) | which version a check uses, the fallback; writes and watches |
| [keys.go](keys.go), [tokens.go](tokens.go), [hop.go](hop.go) | signed strings; the two tokens; signed calls between servers |
| [ring.go](ring.go), [gateway.go](gateway.go) | the hash ring; the public door |
| [cluster.go](cluster.go), [decision_log.go](decision_log.go), [metrics.go](metrics.go) | everything in one process; the audit log; `/metrics` |
| [internal/oracle](internal/oracle/oracle.go) | the simple evaluator that judges all the others |
| [internal/sim](internal/sim/sim.go), [internal/scenarios](internal/scenarios/scenarios.go) | the load simulation and the real HTTP run; the worked examples |

## How it works

![Algorithms: who lets Bob in after two forms of removal, with a plain cache, with rounded versions and with a token; a line of versions that shows which one a check uses for five tokens; the time to walk nested groups against asking the index; and the store reads of 1,000 simultaneous checks with and without the lock table](docs/algorithms.png)

### One number: the version

Every write that changes something becomes one record in the main region's log. Its position is the
**version**. Tuples are never overwritten: each keeps the ranges of versions in which it existed, so
a store that has reached version 900 can still answer for version 812.

One check uses one version, from its first read to its last. The number is picked at the start and
passed to every read, every index question and every cache lookup. A replica may apply ten commits
meanwhile; this check does not see them. A copy that does not have the version says so. It never
answers from another one.

That alone settles form (b) of the new enemy. In every version in which the document lies in the
folder, Bob is already gone from it.

### The freshness token

Form (a) needs more: *which* version is new enough? The app cannot know, so the service tells it.
Before an app saves new content, it sends a **content check**: may Alice edit this? That check runs
at the newest version of all, in the main region. The answer carries a token for that version, and
the app stores it next to the content.

Every later check for that content sends the token. The answer then comes from that version or a
newer one. Bob's removal was committed before the content check, so it is in there.

The token is signed and names its store. An app cannot make one up, and a token from the test system
is refused. It is not secret: it holds a version and a time.

### Rounded versions, and why they are safe

An answer is cached under question *and version*. If every check used the newest version, one write
anywhere would make the whole cache useless. So a check server picks a version once per window, 5
seconds here, and all checks that need nothing newer share it.

Can rounding break the token's promise? No, and the reason is one line in `CheckServer.snapshot`:

```go
if err != nil || needed.Version > use.Version {
    use = needed
}
```

`use` is the rounded version, `needed` comes from the token. Rounding only chooses among versions
that are new enough. If the rounded one is older than the token, the check runs at the token's own
version. That is still shared: everybody who opens the same content sends the same token.
`TestRoundingNeverGoesBelowTheToken` tries 1,200 combinations.

The paper rounds the other way, up to the next step, and waits until that moment has passed. This
lesson rounds down and lets the token win. Both keep the promise.

A check without a token gets no promise about new content. Its delay is bounded by the window plus
the lag. The same goes for a check with the token of content that is older than the removal: the
rounded version is new enough for that content, and it may still have Bob in it. A region that has
heard nothing from the main region for `MaxStale`, one minute, no longer trusts what it has: it
hands every check over, and refuses those it cannot hand over.

### Following the rules

The evaluator asks questions like "is Bob in `doc:roadmap#viewer`?" and takes them apart along the
schema. For each object it reads everything its rules can need in **one round trip**: viewers,
editors, owner, banned people and folders. That reads a few tuples too many and saves a round trip
for each rule.

Every sub-question is cached like a whole one. The next document in the same folder starts with the
folder's answer.

Two details are easy to get wrong:

* **Circles.** While `doc:1` is being worked out, a rule may lead back to `doc:1`. That repeated
  question counts as no. But a no that rests on it is only *provisional*: it holds inside this check
  and must not be cached as the answer for the object in between. `TestProvisionalNoIsNotCached`
  shows the person who would be locked out.
* **Exclusions.** If the list of banned people cannot be read, the check fails. "Nobody seems to be
  banned" is how an error becomes a yes.

### The group index

Groups of groups are slow to walk: each level is a round trip. The index keeps two maps, as
Zanzibar's Leopard index does:

* user to the groups that store this user directly;
* group to every group inside it, at any depth.

Bob is in `eng` if one of the groups inside `eng` is among the direct groups of Bob. No matter how
deep the nesting is, that is one question.

The index follows the change log and is therefore always a little behind. Its entries carry version
ranges like the tuples, and it answers only for versions that it has. Otherwise the evaluator walks
the groups, level by level, up to 100 groups per round trip. That is slower and gives the same
answer, as long as rules and groups together are not nested deeper than 25 levels. The index has no
such limit for groups; the walk stops there and refuses the check. If the log no longer reaches back
to where the index stopped, it is rebuilt from a dump of the replica that is furthest ahead.

An index that answers "as of now" would be wrong in both directions. Behind the check, it lets
former members in. Ahead of the check, it combines a new membership with an old sharing. Both are
regression tests.

### The lock table

When many checks need the same tuples at the same version, the first one starts the read and the
others wait for its result. Four rules keep that safe:

* The read does not belong to the request that started it. If that caller gives up, the read goes on
  for the others.
* If the read fails, all who wait get the error at once. Errors are not kept.
* Results are stored and the waiting list is cleared under one lock, so no request can fall into a
  gap between them.
* Only *reads* are shared, never whole checks. Two groups that contain each other would make two
  checks wait for each other for ever.

If 16 different users are being looked up in one set at the same moment, the set is **hot**. The
next request reads the whole set once, and everybody uses that. Compare [hot
keys](../../caching-layers/hot-keys/).

### When the store fails

Each check server has a circuit breaker with a timeout per read. Five failures in a row open it.
Then reads fail at once, and after two seconds one single probe finds out whether the store is back.

While the store does not answer:

1. a cached answer for the version of the check is used, as always;
2. otherwise an older cached answer, if it is not older than the token and not older than a minute;
3. in another region, the whole check goes to the main region;
4. otherwise the check is refused with status 503 and a reason.

A refusal says `"allowed": false`, so even a client that forgets to look at the status keeps the
door shut.

### Regions

Each region has its own check servers, index and two replicas. A read goes to one replica, and to
the other one too if the first takes longer than 95% of recent reads did (a *hedged* read, at most
one for every ten reads). That limit is too small for a replica that hangs, which would be asked
first by every second read. So a replica that was too slow three times in a row, or gave no answer
within the timeout, is asked last for two seconds. Then one read tries it again.

If a token asks for a version that has not arrived, the server waits up to 50 ms, but only if the
region is that close behind. Otherwise the gateway sends the **whole check** to the main region.
Reading there piece by piece would cost one long round trip per piece. If the main region cannot be
reached, the check is refused.

### The gateway and the hop behind it

The gateway is the only public port. In this order it checks the size of the body, the login token,
the rate of the app, and what the app may do. Then it picks the check server by hashing the object,
so the same document always meets the same cache. A server that does not answer is skipped for two
seconds, and the next one on the ring takes over. "Does not answer" includes the server that accepts
the call and then says nothing: it gets half of the time that is left, and the rest is for the next
one.

It forwards what it *understood*, not the bytes that came in. Otherwise a body that two parsers read
differently could pass the check with one object and be answered for another.

The call to the server behind carries the time that is left, so nobody works for a client that is
gone.

## Worked examples

`make demo` runs all of them on a virtual clock, prints the tables below and checks the claims. The
results are in [tests/regression/golden](tests/regression/golden/), and a regression test compares
them with this page.

### 1. One check, step by step (`one_check.json`)

Bob and Carol are in `backend`, which is in `eng`. `eng` may view `folder:company`, which holds
`folder:plans`, which holds `doc:roadmap`. Alice owns the document, and Carol is banned from it.

| Question | Note | Answer | From | Round trips | Tuple queries |
|---|---|---|---|---|---|
| `doc:roadmap#viewer@user:alice` | the owner | allowed | index | 3 | 23 |
| `doc:roadmap#viewer@user:bob` | through two folders and two groups | allowed | index | 3 | 23 |
| `doc:roadmap#viewer@user:bob` | the same question again | allowed | cache | 0 | 0 |
| `doc:roadmap#viewer@user:carol` | in the same group, but banned from this document | denied | index | 3 | 23 |
| `folder:plans#viewer@user:carol` | the ban is on the document, not on the folder | allowed | index | 2 | 14 |
| `doc:roadmap#viewer@user:dave` | nobody has given Dave anything | denied | index | 3 | 23 |

Three round trips: one for the document and one for each folder. Why Bob may:

```text
doc:roadmap#viewer@user:bob
  doc:roadmap#viewer: through parent folder:plans
  folder:plans#viewer: through parent folder:company
  folder:company#viewer: stored for a group:
  group:eng#member: group index, member of group:backend#member
```

Carol has the same path and one rule more:

```text
doc:roadmap#viewer@user:carol
  doc:roadmap#viewer: taken out by banned
  doc:roadmap#viewer: everybody with doc:roadmap#banned
  doc:roadmap#banned: stored for user:carol
```

### 2. The new enemy (`new_enemy.json`)

Bob has opened the document in every region, so every cache holds a yes. The removal is at 11.0 s,
the new content at 11.1 s. The lag is 1 s in eu-west and 2 s in ap-south.

**a) Removed from the document, then new text is saved.**

| Service | Seconds after the removal | us-east | eu-west | ap-south |
|---|---|---|---|---|
| cache with a 30 s lifetime, no versions | 0.2 | **let in** | **let in** | **let in** |
| cache with a 30 s lifetime, no versions | 3 | **let in** | **let in** | **let in** |
| cache with a 30 s lifetime, no versions | 8 | **let in** | **let in** | **let in** |
| versions rounded to 5 s, no token | 0.2 | **let in** | **let in** | **let in** |
| versions rounded to 5 s, no token | 3 | **let in** | **let in** | **let in** |
| versions rounded to 5 s, no token | 8 | kept out | kept out | kept out |
| versions rounded to 5 s, token | 0.2 | kept out | kept out | kept out |
| versions rounded to 5 s, token | 3 | kept out | kept out | kept out |
| versions rounded to 5 s, token | 8 | kept out | kept out | kept out |

**b) Removed from the folder, then a document is moved in.**

| Service | Seconds after the removal | us-east | eu-west | ap-south |
|---|---|---|---|---|
| cache with a 30 s lifetime, no versions | 3 | **let in** | **let in** | **let in** |
| cache with a 30 s lifetime, no versions | 8 | **let in** | **let in** | **let in** |
| versions rounded to 5 s, no token | 3 | kept out | kept out | kept out |
| versions rounded to 5 s, no token | 8 | kept out | kept out | kept out |
| versions rounded to 5 s, token | 3 | kept out | kept out | kept out |
| versions rounded to 5 s, token | 8 | kept out | kept out | kept out |

The ordinary cache fails in both. Versions alone settle (b), because the answer about the folder and
the fact about the document can no longer come from different moments. They do not settle (a): an
old snapshot is consistent, and still old. The token does.

### 3. What rounding costs and saves (`rounding.json`)

One region with a lag of 1 s, 200 checks a second, three writes a second to documents that have
nothing to do with these checks.

| Rounding | Cache hits | Store reads | Reads per check | Removal seen after (mean) | (longest) | Let in right after, no token | Let in right after, token |
|---|---|---|---|---|---|---|---|
| exact | 14.7% | 91,605 | 7.63 | 1 s | 1 s | 40 of 40 | 0 of 40 |
| 1 s | 30.4% | 64,493 | 5.37 | 1.47 s | 1.95 s | 40 of 40 | 0 of 40 |
| 5 s | 59.5% | 29,091 | 2.42 | 3.52 s | 5.95 s | 40 of 40 | 0 of 40 |
| 10 s | 68.8% | 20,725 | 1.73 | 6.65 s | 10.95 s | 40 of 40 | 0 of 40 |

With exact versions those three writes a second keep emptying the cache. With 5 s the hits go from
14.7% to 59.5% and the reads per check from 7.63 to 2.42. The price is paid by checks without a
token, and by those with the token of content from before the removal: they see it up to 5.95 s late.
For content that was saved after the removal, the last column stays 0 for every step.

### 4. Deep and wide groups (`groups.json`)

A check for a stranger, so that every group has to be ruled out. One round trip to the store takes 3
ms and one question to the index 0.5 ms.

| Groups | Walk: queries | Walk: round trips | Walk: time | Index: time | Index entries for nesting | Entries touched: a person joins | Entries touched: the top group is put into another |
|---|---|---|---|---|---|---|---|
| 1 group | 2 | 1 | 3 ms | 0.5 ms | 0 | 1 | 1 |
| chain, 5 deep | 10 | 5 | 15 ms | 0.5 ms | 10 | 1 | 5 |
| chain, 20 deep | 40 | 20 | 60 ms | 0.5 ms | 190 | 1 | 20 |
| flat, 100 wide | 200 | 2 | 6 ms | 0.5 ms | 99 | 1 | 100 |
| flat, 1,000 wide | 2,000 | 11 | 33 ms | 0.5 ms | 999 | 1 | 1,000 |
| tree, 1,000 groups, 10 each | 2,000 | 12 | 36 ms | 0.5 ms | 2,877 | 1 | 1,000 |

Depth hurts the walk more than width: 20 groups in a chain take 60 ms, 100 groups side by side 6 ms.
The index pays when groups are rearranged. A new person is one entry. Putting a tree of 1,000 groups
into another group is 1,000 entries, and in a tree that is itself nested, once more for every group
above.

### 5. The index falls behind (`index_lag.json`)

Every half second somebody joins or leaves a group, and 20 checks run at the newest version. The
index stops twice. The second time, the log it needs is gone when it comes back.

| Second | Event | Newest version | Index at | By the index | By a walk | Wrong |
|---|---|---|---|---|---|---|
| 1 |  | 2 | 2 | 20 | 0 | 0 |
| 1.5 |  | 3 | 3 | 20 | 0 | 0 |
| 2 | index stops | 4 | 3 | 0 | 20 | 0 |
| 2.5 |  | 5 | 3 | 0 | 20 | 0 |
| 3 |  | 6 | 3 | 0 | 20 | 0 |
| 3.5 |  | 7 | 3 | 0 | 20 | 0 |
| 4 | index starts | 8 | 8 | 20 | 0 | 0 |
| 4.5 |  | 9 | 9 | 20 | 0 | 0 |
| 5 |  | 10 | 10 | 20 | 0 | 0 |
| 5.5 |  | 11 | 11 | 20 | 0 | 0 |
| 6 | index stops | 12 | 11 | 0 | 20 | 0 |
| 6.5 |  | 13 | 11 | 0 | 20 | 0 |
| 7 |  | 14 | 11 | 0 | 20 | 0 |
| 7.5 |  | 15 | 11 | 0 | 20 | 0 |
| 8 | log lost, index starts | 16 | 16 | 20 | 0 | 0 |
| 8.5 |  | 17 | 17 | 20 | 0 | 0 |
| 9 |  | 18 | 18 | 20 | 0 | 0 |
| 9.5 |  | 19 | 19 | 20 | 0 | 0 |

The answers are the same as the oracle's all the time. With an index that answers whatever it knows,
20 of these 360 answers are wrong.

### 6. One group gets very busy (`hot_group.json`)

1,000 checks for one group at the same moment, with real goroutines. The index is off and nothing is
cached. Each check needs two queries.

| Asked for | Service | Store reads | Queries that waited for another read | Allowed |
|---|---|---|---|---|
| one person | no lock table | 2,000 | 0 | 1,000 |
| one person | lock table | 2 | 1,998 | 1,000 |
| 1,000 people | no lock table | 2,000 | 0 | 500 |
| 1,000 people | lock table, one read per person | 1,001 | 999 | 500 |
| 1,000 people | lock table, hot group read whole | 18 | 1,982 | 500 |

For one person the lock table is enough. For 1,000 different people it can only share the list of
nested groups. 16 lookups of single people are allowed, and then the group is read whole.

### 7. The store stops answering (`outage.json`)

40 checks a second with 1 s rounding. From second 3 to second 11 no read comes back.

| Second | Event | Breaker | Calls to the store | Answered with the store | Answered from cache | Refused | Wrong | Slowest |
|---|---|---|---|---|---|---|---|---|
| 1 |  | closed | 36 | 36 | 4 | 0 | 0 | 0 ms |
| 2 |  | closed | 37 | 37 | 3 | 0 | 0 | 0 ms |
| 3 | store hangs | open | 10 | 0 | 11 | 29 | 0 | 400 ms |
| 4 |  | open | 0 | 0 | 8 | 32 | 0 | 0 ms |
| 5 |  | open | 2 | 0 | 7 | 33 | 0 | 400 ms |
| 6 |  | open | 0 | 0 | 5 | 35 | 0 | 0 ms |
| 7 |  | open | 2 | 0 | 6 | 34 | 0 | 400 ms |
| 8 |  | open | 0 | 0 | 5 | 35 | 0 | 0 ms |
| 9 |  | open | 2 | 0 | 6 | 34 | 0 | 400 ms |
| 10 |  | open | 0 | 0 | 6 | 34 | 0 | 0 ms |
| 11 | store works again | closed | 29 | 29 | 4 | 7 | 0 | 0 ms |
| 12 |  | closed | 30 | 30 | 10 | 0 | 0 | 0 ms |
| 13 |  | closed | 34 | 34 | 6 | 0 | 0 | 0 ms |
| 14 |  | closed | 28 | 28 | 12 | 0 | 0 | 0 ms |
| 15 |  | closed | 25 | 25 | 15 | 0 | 0 | 0 ms |

This run plays one check after the other, so the breaker knows of five timeouts before the sixth
check begins. After that only the probe waits, and costs two calls every two seconds. In a real
service checks overlap: all that begin before the fifth timeout is over wait as well. With 40
uncached checks a second on the real clock those are about 20 checks and 32 calls to the store, and
not 5 and 10. The refused checks of second 11 came before the probe. No answer is wrong at any time.

### 8. A second request for slow reads (`hedging.json`)

20,000 reads from a replica. One in 100 takes 30 to 60 ms.

| Second request | p50 | p99 | p99.9 | Extra reads |
|---|---|---|---|---|
| no second request | 2.21 ms | 32.31 ms | 56.56 ms | 0% |
| after the 95th percentile | 2.21 ms | 6.79 ms | 8.99 ms | 5.49% |
| after 20 ms | 2.21 ms | 21.58 ms | 24.31 ms | 1.08% |

The delay comes from the store's own recent speed. A fixed 20 ms is too late for most of the gain.

## Usage

An app needs three habits:

```go
// 1. Before saving content: a content check. Store its token with the content.
answer := permissions.ContentCheck(doc, "editor", user)
if !answer.Allowed { return errForbidden }
db.Save(doc, newText, answer.Token) // in one transaction

// 2. Before showing content: a check with the token of that content.
content := db.Load(doc)
answer = permissions.Check(doc, "viewer", user, content.Token)

// 3. Everything except status 200 with allowed: true means no.
if err != nil || !answer.Allowed { return errForbidden }
```

The code is a sketch; the real calls are in [API](#api). After changing permissions, an app may also
store the token that the write returned. Then a person who was just let in does not have to wait for
the next window.

To list what somebody can open, do not send one check per row for thousands of rows. Filter by a
search index first and check what is left. This lesson does not build that index; `watch` is what
would feed it.

## Real-world examples

What these pages said when this lesson was written (December 2026):

* **Google Zanzibar.** [The paper](https://www.usenix.org/system/files/atc19-pang.pdf) (USENIX ATC
  2019) is the source of the model and of most ideas here: tuples, rewrite rules, zookies (our
  freshness tokens), the content-change check, the new enemy, rounded evaluation times, the lock
  table, whole reads of hot objects, hedged requests and the Leopard index. It reports more than two
  trillion tuples in more than 30 locations, 4.2 million checks a second at the peak, and a median
  check of about 3 ms.
* **SpiceDB** has four [consistency levels](https://authzed.com/docs/spicedb/concepts/consistency)
  per request. `at_least_as_fresh` takes a ZedToken and is what a token does here;
  `fully_consistent` is our content check; `minimize_latency` leaves the window for the new enemy
  open. Its page on [read after write](https://authzed.com/docs/spicedb/concepts/read-after-write)
  describes the quantization interval, 5 seconds by default, and the same trade: a longer one helps
  the cache and delays changes.
* **SpiceDB, sharing answers.** [This
  article](https://authzed.com/blog/hotspot-caching-in-google-zanzibar-and-spicedb) explains why the
  same sub-question should always go to the same server.
* **OpenFGA** offers [two modes](https://openfga.dev/docs/interacting/consistency) per query:
  `MINIMIZE_LATENCY` may use the cache, `HIGHER_CONSISTENCY` skips it and reads the database. Its
  cache is off by default. The page says that tokens like zookies are not supported yet. With the
  cache on, form (a) then needs the slower mode.

## Trade-offs

| Choice | Buys | Costs |
|---|---|---|
| Version in the cache key | Nothing to delete, no race between delete and refill | A new version starts with an empty cache; rounding is needed |
| Rounded versions | Shared answers: 14.7% to 59.5% hits in example 3 | Checks without a token, or with an older one, see changes later |
| Token stored by the app | The promise holds in every region, without any state here | Every app must store and send it. One that forgets has the old problem |
| Whole check to the main region when a region is behind | One round trip, right at once | The p99 is that round trip: 191 ms in ap-south |
| Refuse on errors | Nobody gets in by accident | An outage of the store is felt by users at once |
| Group index | Depth no longer matters | Memory, one more thing that lags, and expensive changes high up in the tree |
| One round trip per object | No extra trip for each rule | A few tuples are read for nothing |
| Hot sets read whole | 18 instead of 1,001 reads | A set with a million members is a large read; cap it before production |
| One log for everything | One simple number for "how new" | All writes go through one place; see 100x |

## Back-of-the-envelope

* **Why the index.** A document three folders deep, each shared with a group tree of depth 5: each
  of the 4 objects takes one round trip, and its groups up to 5 more. That is 24 round trips, at 3
  ms about 72 ms. With the index it is 4 round trips and 4 questions, about 14 ms.
* **Cache size.** 10,000 checks a second, 58% of them new, 10 seconds worth keeping, 300 bytes each:
  58,000 answers or 17 MB for the whole answers. Sub-answers multiply that by the length of the
  chain. It is small either way.
* **Load on the store.** 10,000 checks a second times 5.4 queries is 54,000 a second, spread over 6
  replicas. Without cache and index it would be 552,000.
* **How long is Bob dangerous?** For content that was saved after his removal, with its token: not
  at all. For older content, or without a token: up to the rounding plus the lag, about 6 s in
  eu-west and 7 s in ap-south.
* **Old versions.** 5 minutes of history at 100 writes a second are 30,000 commits. At 400 bytes
  each that is 12 MB of log.

## Failure modes

| What happens | What the service does | Test |
|---|---|---|
| A person is removed, content is added | The token forces a version with the removal, in every region | `TestRemovedUserCannotOpenNewContentInAnyRegion` |
| A region is behind the token | The whole check goes to the main region | `TestARegionThatIsBehindHandsTheCheckOver` |
| A region is cut off | Newer tokens are refused, old content for one minute more, writes fail | `TestRegionCutOff`, `TestACutOffRegionStopsAnsweringAfterAMinute` |
| The store hangs or fails | Cached and new enough, or 503; recovers by itself | `TestStoreOutage`, `TestStoreDownMeansCachedOrRefused` |
| One of the two replicas hangs | The second request answers, or a few reads wait for the timeout. Then the replica is asked last. It does not hold the region back | `TestReplicasShareTheReadsAndCoverForEachOther`, `TestAReplicaThatHangsIsAskedLast`, `TestOneStuckReplicaDoesNotHoldTheRegionBack` |
| A read fails in the middle of a check | The check fails, and no answer to it is cached | `TestAnErrorIsNeverAnAnswer` |
| The index stops, or the log is lost | Groups are walked; the index is rebuilt from a dump | `TestIndexStoppedAndRestarted`, `TestIndexStartsAgainFromTheReplicaThatIsAhead` |
| A check server dies | The next one on the ring answers, with a cold cache | `TestCheckServersKilledUnderLoad` |
| A check server accepts calls and says nothing | It gets half of the time, then the next one answers and it is skipped | `TestTheNextServerCoversForASilentOne` |
| An answer breaks off in the middle | It counts as no answer | `TestAnAnswerThatBreaksOffIsNone` |
| The caller that started a shared read gives up | The read goes on for the others | `TestWaitersSurviveTheLeadersCancellation` |
| The caller of the breaker's probe gives up | The next call becomes the probe | `TestAbandonedProbeMakesRoomForTheNextOne` |
| Groups contain each other | Every group is visited once | `TestGroupCyclesEnd`, `TestGroupsThatContainEachOther` |
| A rule nests too deep, or groups that have to be walked | Status 422 with a reason, not an endless check | `TestLimits` |
| Login expired or forged, unknown app | 401, and the reason goes to the log only | `TestLoginsAtTheGateway` |
| An app asks about a type it may not use | 403 | `TestLoginsAtTheGateway`, `TestGatewayRoutes` |
| A recorded internal call is sent again | Refused: each call works once, and on one server only | `TestOnlySignedCallsGetIn`, `TestARecordedCallWorksOnNoOtherServer` |
| A client sends half a request, or does not read | The connection is closed after 15 or 30 seconds, and nobody else waits for it | `TestNobodyHoldsAConnectionForEver`, `TestAClientThatDoesNotReadMetricsStopsNobody` |

## Security

**What the gateway checks.** Bodies above 64 KB are refused. The login token is signed with
HMAC-SHA256, names the app and ends. The rights of the app (which object types, writing, reasons)
are kept at the gateway and not in the token, so taking one away works at once. Preconditions count
too: an app cannot probe a type it may not use by writing "if this tuple exists".

Reasons and trees are a right of their own, because they name the folders and groups on the way,
whatever types the app may use. Both `explain` and `/v1/expand` need it. `read` and `watch` do not:
they show only what is stored on the app's own types, though that includes the names of groups that
a document is shared with.

**What the gateway does not check.** The app says who the user is. A permission service cannot know
whether the app has checked the user's own login. An app that lies about the user can read anything
of its own types, so give each app as few types as possible.

**Fail closed.** `Allowed` is set in one single place, from a complete answer. Every other way out
of the code is an error, and every error is a refusal. Unknown JSON fields are refused as well: a
misspelt `"tokn"` must not quietly become a check without a token.

**Tokens and keys.** Logins, freshness tokens and internal calls have a key ring each, and the
purpose is part of what is signed, so one kind cannot be passed off as another. To rotate a key: add
it everywhere, let it sign, and remove the old one when nothing signed with it is left. For logins
that is an hour. Freshness tokens live as long as the content, so keep their old keys for verifying.
If such a key leaks, remove it, and let the apps get new tokens with a content check.

**Between the servers.** Check servers and the write server accept only calls that the gateway has
signed. The signature covers the server that the call is for, path, body, app, time left and a number
that works once. Each server remembers the numbers for at least twenty seconds. One that has just been
started again has forgotten them, so for ten seconds a recorded call would work there once more. For
a check that is harmless. A write server that can restart on its own has to keep the numbers, or wait
ten seconds before it takes the first call.

**Logs.** The decision log holds who asked what, the answer, the version and the reason. It never
holds a token or a key, and tests look for them there. Names of people and what they open are
personal data: limit who can read this log, and how long it is kept.

**What production needs beyond this.** TLS at the gateway, and mutual TLS between the servers
instead of a shared secret (the [sidecar lesson](../../patterns/sidecar/) shows a common way). Keys
from a key store, not from the environment. `/metrics` on an internal port. Short-lived logins from
an identity provider. A second person's approval for changes to the schema and to the rights of
apps.

## Going deeper: running it at scale

![Scaling: the load simulation with four versions of the service and their wrong answers; reads and delay by rounding step; the outage second by second; the effect of a second request on the p99; and the capacity plan at 1x, 10x and 100x](docs/scaling.png)

### 1. Scaling

* **Check servers** hold only caches. Add as many as you need; the ring moves only the objects of
  the new server. When one object is too hot for one server, let the ring give it to several, as in
  [consistent hashing](../../consistent-hashing/) with bounded load.
* **Sub-questions** are answered on the server of the *document*. Zanzibar sends each sub-question
  to the server that owns *its* object, so one folder's answer is kept once and not on every server.
  That adds hops and pays when the same folders are seen from everywhere.
* **Reads** scale with replicas. **Writes** go through one log. That is fine for a long time: people
  change permissions rarely.
* **The index** fits in memory for a long time. Later it is split by user for the first map and by
  group for the second.

### 2. Consistency

* One check, one version. A write is seen completely or not at all.
* With a token: never older than the token. Without: at most the rounding plus the lag, and never
  more than a minute.
* Two servers may use different rounded versions at the same moment. After a failover a checker
  without a token can therefore see a slightly older state than before. With a token that cannot
  matter.
* If the main store is restored from a backup, versions are used again for other commits. Give the
  store a new name then (`StoreName`): all old tokens are refused, and the apps get new ones with
  content checks.

### 3. Failure handling

The order of the fallbacks is the important part: exact answer from the cache, answer from the
store, older answer that is still new enough, the main region, refusal. Each step is as right as the
one before it for the question "is this at least as new as the token?". Only the age differs.

For the few people who must work during a long outage, do not weaken the service. Prepare another
way in, such as a break-glass account whose every use wakes somebody up.

### 4. Observability

Every call to the API is one JSON line with its `request_id`, app, route, status and time. Every
check that passes the gateway is in the decision log with the same id, also if it was refused because
no server or no main region could be reached. What the gateway turns away itself (login, rate, rights,
a bad body) is in the request log only. `GET /metrics` has:

| Metric | What to look at |
|---|---|
| `permission_decisions_total{answer,from}` | refused by reason; the share of `cache`, `index` and `walk` |
| `permission_tuple_reads_total{region,how}` | `store` against `waited` and `kept` |
| `permission_breaker_state`, `permission_breaker_opened_total` | which server lost which store |
| `permission_replica_age_seconds` | the lag, and a region that hears nothing |
| `permission_index_version` against `permission_version` | an index that has stopped |
| `permission_hedged_reads_total` | rising: a replica is getting slow |
| `gateway_request_seconds`, `gateway_failovers_total` | the time apps see; check servers that die |

Alerts: any refusal rate above 0.1% for five minutes; replica age above 10 s; the index more than
100 versions behind for a minute; `walk` above a few per cent. And one that no metric gives you:
every minute, take some fresh answers from the decision log and work them out again with the slow,
simple evaluator at the same version, before that version is cleaned up. The [cache consistency
checker](../../caching-layers/cache-consistency-checker/) does this for plain values.

### 5. Load test

`make load-test` first plays the same 30 seconds of traffic against four versions of the service:
1,000 checks a second in three regions, 3,000 documents (Zipf), a tree of 300 folders and a tree of
200 groups. 60 people lose access just before new content is saved and come back three times within
six seconds. 60 others are let in just before that, and come three times as well. The rounding is 5 s,
the lag 300 ms in eu-west and 600 ms in ap-south. Every answer is compared with an oracle that evaluates the
plain model.

| Service | p50 | p95 | p99 | Store reads per check | Cache hits | Handed to the main region |
|---|---|---|---|---|---|---|
| no cache, no index | 5.51 ms | 37.43 ms | 192.59 ms | 55.2 | 0% | 450 |
| cache | 2.98 ms | 33.36 ms | 191 ms | 17.2 | 42.4% | 450 |
| cache + index | 3 ms | 18.57 ms | 191 ms | 5.4 | 42.4% | 450 |
| cache + index, tokens ignored | 2.7 ms | 17.41 ms | 21.62 ms | 5.2 | 46.2% | 0 |

| Service | Checks | Allowed | Denied | Refused | Wrongly allowed | Wrongly denied | Removed people let in |
|---|---|---|---|---|---|---|---|
| no cache, no index | 30,420 | 25,261 | 5,159 | 0 | **0** | 0 | 0 of 180 |
| cache | 30,420 | 25,260 | 5,160 | 0 | **0** | 0 | 0 of 180 |
| cache + index | 30,420 | 25,260 | 5,160 | 0 | **0** | 0 | 0 of 180 |
| cache + index, tokens ignored | 30,420 | 25,263 | 5,157 | 0 | **83** | 80 | 83 of 180 |

How to read it:

* The cache takes the store reads from 55.2 to 17.2 per check, and the index to 5.4. The median
  barely notices the index. The p95 does: 33.36 ms to 18.57 ms.
* The p99 of 191 ms is the distance to ap-south. Those are the 450 checks, 1.5%, whose token was
  newer than their region. They are the price of the promise.
* Without tokens that price is gone, and 83 of 180 visits by removed people succeed. And at 80 of
  180 visits somebody who had just been let in was turned away.
* "Wrong" means: right for no version between the content's token and now.

The simulation handles one request after the other on a virtual clock. An answer that is still being
worked out makes later requests for it wait for the rest of that time.

Then the real service runs on loopback ports for a moment: 16 clients, a writer that removes 40
people one after the other, and a check server that is killed halfway. It checks answers, never
speed. One run on a shared machine with 4 cores:

```text
checks answered                                   4000
refused                                           0
answers that differ from the oracle               0
removed people let in to new content              0 of 120 visits
a check server died and the ring moved on         true
speed on this machine (not checked)               3048 checks/s, p50 510µs, p99 11.85ms
PASS
```

### 6. Capacity planning

|  | 1x | 10x | 100x |
|---|---|---|---|
| Peak checks/s | 10,000 | 100,000 | 1,000,000 |
| Stored tuples | 50,000,000 | 500,000,000 | 5,000,000,000 |
| Writes/s | 100 | 1,000 | 10,000 |
| Tuple queries/s that reach the stores | 54,000 | 540,000 | 5,400,000 |
| Check servers, all regions | 9 | 39 | 339 |
| Replicas per region | 2 | 5 | 37 |
| Size of one copy of the store | 12.5 GB | 125 GB | 1250 GB |
| Answer cache per region | 0.01 GB | 0.06 GB | 0.58 GB |
| Group index per region | 1.5 GB | 15 GB | 150 GB |
| Change log, 5 minutes | 12 MB | 120 MB | 1200 MB |

The plan assumes 5.4 queries per check and 42% cache hits (measured above), and guesses the rest:
3,000 checks/s per check server at 60% load, 50,000 queries/s per replica, one server and one
replica more than needed in each region, 250 bytes per tuple, 300 per answer, 60 per index entry with
one entry for every two tuples.
Replace the guesses with your own measurements. The formulas are in
[scenarios.go](internal/scenarios/scenarios.go) (`RunCapacity`).

#### What changes at 10x and 100x

**10x** (100,000 checks/s, 500 million tuples). The design stays. A copy of the store no longer fits
into the memory of one small machine, so it needs an ordinary database that can read old versions.
Watch the hot objects: at this size one shared folder is a problem of its own. Send sub-questions to
the server that owns them.

**100x** (1 million checks/s, 5 billion tuples, 10,000 writes/s). One log is now the limit. Split
the store by object, and replace the log position with a timestamp that all parts agree on. Zanzibar
gets it from Spanner's clocks. The token then carries that time, and the rule "never older than the
token" stays word for word. The index becomes a service of its own, with a nightly build and a small
layer for changes since then. Give important apps their own servers, so that one busy app cannot
slow down the others.

## API

All calls are `POST` with JSON and `Authorization: Bearer <login token>`. `X-Region` stands for the
region whose gateway you reached (default `us-east`). The samples come from the running server;
tokens are shortened.

| Path | Body | Answer |
|---|---|---|
| `/v1/check` | `object`, `relation`, `user`, optional `token`, `explain` | `allowed`, with `explain` if asked and permitted |
| `/v1/content-check` | the same without a token | `allowed`, and the `token` to store if it is yes |
| `/v1/write` | `add`, `remove` (tuples), optional `if` with `exists`, `absent`, `unchanged` | `token` |
| `/v1/read` | `object`, `relation`, optional `token` | the stored `tuples`, no rules |
| `/v1/expand` | `object`, `relation`, optional `token` | the `tree`; groups are named, not opened. Needs the right to ask for reasons |
| `/v1/watch` | `token`, optional `types`, `limit`, `wait_ms` (at most 10,000) | `events` in commit order, and the `token` to go on with |
| `/v1/lab` | `do`, optional `region`, `server` | only with `-lab` and the operator's login: breaks and repairs things |
| `GET /health`, `GET /metrics` | | liveness, Prometheus text |

```text
POST /v1/check          {"object":"doc:roadmap","relation":"viewer","user":"user:bob"}
200                     {"allowed":true}

POST /v1/write          {"remove":["group:backend#member@user:bob"]}          (the directory app)
200                     {"token":"dev.bGVzc29uLWU2...pfD9s"}

POST /v1/content-check  {"object":"doc:roadmap","relation":"editor","user":"user:alice"}
200                     {"allowed":true,"token":"dev.bGVzc29uLWU2...BWYgw"}

POST /v1/check          {"object":"doc:roadmap","relation":"viewer","user":"user:bob",
X-Region: ap-south       "token":"dev.bGVzc29uLWU2...BWYgw","explain":true}
200                     {"allowed":false,"explain":{"server":"us-east-1","region":"us-east","version":2,
                         "source":"index","work":{"questions":9,"cached":2,"reads":23,"trips":3,"index":1,
                         "walked":0,"index_miss":0}}}

POST /v1/check          {"object":"doc:roadmap", ... ,"token":"made-up"}
400                     {"allowed":false,"reason":"bad_token","error":"the freshness token was not
                         issued by this service","request_id":"261cced9e8ffbd46"}

POST /v1/write          {"add":["doc:roadmap#viewer@user:erin"],
                         "if":{"unchanged":[{"object":"doc:roadmap","since":"dev.bGVzc29uLWU2...BWYgw"}]}}
409                     {"allowed":false,"reason":"precondition_failed","error":"a precondition does not
                         hold: doc:roadmap has changed since that token","request_id":"e6025901004cd46e"}

POST /v1/check          {"object":"doc:unknown","relation":"viewer","user":"user:bob"}   (the store is down)
503                     {"allowed":false,"reason":"store_unavailable","error":"the permission store does
                         not answer","request_id":"81f672e560df4ace"}
```

The check from ap-south was answered by `us-east-1`: the removal had not arrived there yet.

Status codes: 400 for a bad request or token, 401 login, 403 the app may not, 409 precondition, 410
the watch token is older than the log, 413 body too large, 422 too deep or too wide, 429 too many
requests, 503 no answer now (with `Retry-After`). A denied check is a 200 with `"allowed":false`.

If a write gets no answer (503 `no_server` or `deadline`), it may have happened. Do not just send it
again: if somebody removed Bob in the meantime, a repeated "add Bob" lets him in once more. Read the
object first, or send the write with `if.unchanged` and a token from before the first try. A 409 then
means "look again"; the change may be your own. Repeating a write blindly is safe only if nobody else
changes the same tuples.

A 409 for `if.unchanged` is also the answer when nobody can tell any more: the object has no tuples,
and the token is older than the five minutes that the store looks back.

## How to run

Go 1.22 or newer, standard library only.

```bash
cd system-design/full-systems/permission-service
make test        # unit, integration (real HTTP on random ports) and regression tests
make test-race   # the unit and integration tests under the race detector (needs a C compiler)
make demo        # every worked example, with its checks
make run         # the service on 127.0.0.1:18155 (Ctrl-C stops it)
make run-all     # the demo, then a smoke check against the server on 127.0.0.1:18155
make load-test   # the load simulation, then a short real HTTP run
make golden      # regenerate tests/regression/golden/*.json after an intended change
```

With `make run` in another terminal:

```bash
. bin/logins.env     # DOCS, DIRECTORY, SEARCH and OPERATOR: one login token per app
ask() { curl -s -H "Authorization: Bearer $1" -H "X-Region: $2" -d "$4" localhost:18155/v1/$3; }

# give the regions ten seconds after the start: they are behind, and versions are rounded to 5 s
ask $DOCS eu-west check '{"object":"doc:roadmap","relation":"viewer","user":"user:bob","explain":true}'

# take Bob's access away, and save new content
ask $DIRECTORY us-east write '{"remove":["group:backend#member@user:bob"]}'
ask $DOCS us-east content-check '{"object":"doc:roadmap","relation":"editor","user":"user:alice"}'

# without the token the caches still say yes for a few seconds; with it they do not
ask $DOCS eu-west check '{"object":"doc:roadmap","relation":"viewer","user":"user:bob"}'
ask $DOCS eu-west check '{"object":"doc:roadmap","relation":"viewer","user":"user:bob","token":"PUT-IT-HERE"}'

# break things: store-down, store-hang, store-up, cut, repair, index-stop, index-start, lose-log, kill, revive
ask $OPERATOR us-east lab '{"do":"store-down"}'
ask $DOCS us-east check '{"object":"doc:new","relation":"viewer","user":"user:bob"}'
curl -s localhost:18155/metrics | grep -E 'decisions|breaker_state'
```

`go run ./cmd/server -help` lists the options, among them `-rounding` and `-schema`. Keys come from
`PERMISSION_LOGIN_KEYS`, `PERMISSION_TOKEN_KEYS` and `PERMISSION_HOP_KEYS` as `id:hex,id:hex`, the
signing key first. What is not set is random and ends with the process. The store of this lesson ends
with the process too, and its versions begin at 1 again, so the server gives the store a new name at
every start. Freshness tokens from before a restart are then refused, whatever keys are set.

## Tests

* **Unit tests** stand next to the code: every rule of the schema language and its errors, versions
  and cleaning, the index against one built from nothing after 600 random changes, the breaker's
  probe, the lock table's waiters, the limits, tokens and signatures, the gateway's order of checks,
  replicas and servers that hang, and clients that do not read or write.
* **Integration tests** (`tests/integration`): a **property test** with random schemas, tuples,
  writes and faults, 60 worlds and 86,400 checks; a **stress test** with many goroutines while the
  index stops and the log is cut; and the running service over HTTP while the store fails, the index
  stops, check servers die, a region is cut off, and logins are forged.
* **Regression tests** (`tests/regression`): the golden files, this page's tables against them,
  `TestRemovedUserCannotOpenNewContentInAnyRegion` (four ways to lose access, three roundings, six
  moments, three regions), and named bugs, such as `TestRegression_StaleIndexLetsAFormerMemberIn`
  and `TestRegression_OutageFallbackIgnoresTheToken`. Where a bug has a switch, the test first shows
  that it does harm.

The [oracle](internal/oracle/oracle.go) that judges the answers shares only the schema with the
service. It replays the commits into plain sets and follows the rules by recursion.

## Common mistakes

* **A cache key without a version, and a short lifetime.** "It is only 30 seconds" is 30 seconds in
  which every removal fails, and it mixes old and new facts in one answer.
* **Deleting cache entries on change.** One group can be behind a million answers. Which ones do you
  delete?
* **Checking first and reading the content later** with an older token. Load the content and its
  token together, then check with that token.
* **Taking the content's token too early.** Do the content check right before the save, not when the
  editor opens. A removal in between would be newer than the token.
* **Reading the banned list with an ignored error.** See `TestAnErrorIsNeverAnAnswer`.
* **An index "as of now".** It must know its version, or it is wrong in both directions.
* **Caching a no that came out of a circle.**
* **Sharing whole checks between requests.** Groups that contain each other then make them wait for
  ever.
* **Tying a shared read to the first caller's cancellation.**
* **Returning 200 with an empty body on errors.** Say no in the body as well.
* **Giving every app every type.** The service then trusts its weakest caller.

## Further reading

* Ruoming Pang and others, ["Zanzibar: Google's Consistent, Global Authorization
  System"](https://www.usenix.org/system/files/atc19-pang.pdf), USENIX ATC 2019.
* SpiceDB documentation: [consistency](https://authzed.com/docs/spicedb/concepts/consistency) and
  [read after write](https://authzed.com/docs/spicedb/concepts/read-after-write).
* OpenFGA documentation: [query consistency
  modes](https://openfga.dev/docs/interacting/consistency).
* In this repo: [replication and read replicas](../../databases/replication-read-replicas/), [hot
  keys](../../caching-layers/hot-keys/), [cost-aware
  eviction](../../caching-layers/cost-aware-eviction/) (which answers to keep when some are more
  expensive to work out) and [query-result caching](../../caching-layers/query-result-caching/).

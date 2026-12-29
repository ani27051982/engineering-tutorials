# Distributed job scheduler (Go)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--system-design-full-systems-job-scheduler.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Author: Animesh Kumar Dubey

Almost every company runs a pile of jobs on a timer: send the 9 AM digest,
renew subscriptions at midnight, rebuild a report every hour, retry a
failed webhook in ten minutes, run a nightly extract, transform and load
pipeline whose steps depend on each other. On one machine, `cron` does
this. Once there are many tenants, hundreds of thousands of jobs, and
machines that crash, pause and disagree about the time, the hard questions
appear. Which machine fires a job? What if two of them do? What if none
does because the owner died? What happens at 02:30 on the night the clocks
spring forward? What happens when 40,000 jobs are all due at midnight, or
when the scheduler was down for an hour and every missed run wants to
catch up at once? And what does "run exactly once" even mean when a worker
can do the work and then die before it says so?

This lesson answers those questions the way a senior engineer would in a
"design a distributed job scheduler" interview, but with working code: a
multi-tenant scheduler for cron, one-off and DAG jobs, with its own cron
parser (time zones and daylight saving), a time-bucketed due index,
partitions owned by leases with fencing tokens, at-least-once dispatch with
an execution record for exactly-once effects, misfire policies, smearing,
spread windows, weighted fair queuing between tenants, and an HTTP API.
A discrete-event simulation runs the real code through one whole day with
100,000 job definitions, a midnight spike, a zombie scheduler and a one-hour
outage.

There is no basic version of this system elsewhere in the repo. It builds
on several smaller lessons: [leader election](../../leader-election/)
(leases and fencing tokens), [exactly-once processing](../../messaging/exactly-once/)
(dedupe by idempotency key), [dead-letter queues](../../messaging/dead-letter-queues/),
[retry with backoff](../../patterns/retry-backoff/),
[idempotency keys](../../patterns/idempotency-keys/) and
[auto-scaling](../../scalability/auto-scaling/) (the worker fleet).

## The problem

A scheduler turns "run this at these times" into actual runs. Three things
make that hard at scale.

1. **Firing exactly once is a distributed agreement problem.** Many
   scheduler nodes share the work. If ownership of a job is unclear for a
   moment (a node froze in a garbage-collection pause, its lease ran out,
   another node took over, then the first one woke up), the same time can
   fire twice. If a node dies holding a job, it must not fire zero times
   either.
2. **Execution is at-least-once, effects must not be.** A worker can do the
   work (charge the card, send the email) and crash before it reports
   success. The run is redelivered and done again unless something
   remembers that the effect already happened.
3. **Time is lumpy.** Humans pick round numbers: a large share of all jobs
   is due at 00:00, and at the top of each hour. Outages turn into catch-up
   storms. One tenant can dump 25,000 jobs at 13:00. Daylight saving makes
   some local times not exist and others happen twice.

## When to use it, and when not to

Use a distributed scheduler like this when:

* many teams or customers define their own schedules (a multi-tenant
  product feature, or an internal platform),
* the number of jobs or runs outgrows one machine's `cron`, or one machine
  is too big a single point of failure,
* a missed or doubled run costs money (billing, payouts, reminders), so you
  need history, retries, dead letters and a clear "ran once" guarantee.

Do not use it when:

* a handful of jobs on one host is enough: plain `cron` or a systemd timer
  with monitoring is simpler and well understood,
* the work is event driven, not time driven: use a queue and consumers
  ([back-pressure](../../messaging/back-pressure/), [dead-letter queues](../../messaging/dead-letter-queues/)),
* you need long-running, stateful business processes with many steps and
  waits (days, human approvals): a durable workflow engine fits better than
  a DAG of short steps,
* you need hard real-time precision (milliseconds): a general scheduler
  measures lateness in seconds.

### Requirements

Functional:

* Create, read, pause, resume and delete jobs per tenant. A job is a cron
  expression in an IANA time zone, a one-off time, or a DAG of steps.
* Every due run executes; every run's effect happens once. Runs have
  history (state, attempts, lateness, who fired them).
* Retries with exponential backoff and jitter, a maximum number of
  attempts, then a dead-letter queue.
* Per-job concurrency policy (allow, forbid, replace), timeouts, and
  cancellation of a running run.
* Misfire policies for runs that could not fire on time (fire once now,
  fire all, skip), with smearing of catch-up runs.
* Priorities, per-tenant quotas and fair sharing of workers between
  tenants.

Non-functional (the numbers this lesson is built and measured for):

| requirement | target | where it is measured |
| --- | --- | --- |
| scale | 100,000 job definitions, about 400,000 runs a day, 100 tenants | one-day simulation |
| lateness of ordinary runs | p50 0 s, p99 under 5 s outside bursts | `run_lateness_seconds`, simulation |
| midnight-sharp jobs | p99 under 60 s for 4,000 runs due at 00:00 | simulation |
| fairness | a tenant's burst does not delay other tenants by more than a few seconds | simulation, 13:00 burst |
| exactly once | 0 missing runs, 0 duplicate effects, also across a scheduler crash | simulation, real HTTP run |
| failover | a crashed scheduler's partitions fire again within about 1.5 lease TTLs | simulation (12 s for a 10 s TTL) |
| availability | any scheduler node or worker may die at any time | tests and simulation |

## Architecture

![Architecture: tenants and operators call stateless API nodes; the API writes jobs into the database (jobs, due_index, leases, runs, executions, queue and dead letters); scheduler nodes own partitions by lease, read due jobs and commit fires with their token; workers lease runs, heartbeat, apply effects once through the execution record and ack; logs and metrics flow to observability](docs/architecture.png)

```mermaid
flowchart LR
  T[Tenants] -->|POST /v1/jobs| API[API nodes]
  OPS[Operators] -.->|pause, cancel, DLQ| API
  API --> DB[(Database: jobs, due_index, leases, runs, executions, queue)]
  subgraph Schedulers
    S1[sched-1]
    S2[sched-2]
    SN[sched-N]
  end
  S1 <-->|renew lease, read due| DB
  S2 -->|commit fire with fencing token| DB
  subgraph Workers
    W1[worker]
    W2[worker]
  end
  W1 <-->|lease run, heartbeat, ack| DB
  W2 -->|apply effect once| DB
  W1 -.-> M[Logs and /metrics]
  API -.-> M
```

### High-level design

Four kinds of service share one database. In this lesson they run in one
process (the store is in memory behind one mutex, which gives the same
linearizable transactions a SQL primary gives), but each talks to the
store only through calls that map to one database transaction.

| service | file | state | scales by |
| --- | --- | --- | --- |
| API nodes | `service.go` | none | adding nodes behind a load balancer |
| Scheduler nodes | `scheduler.go` | which partitions it owns (soft state) | more partitions per node, more nodes |
| Workers | `runtime.go` | the run it is executing | adding workers (autoscale on queue depth) |
| Database | `store.go` | everything | partitioning by `partition` (see "10x and 100x") |

A run's life: the API writes the job with its first `next_fire_at`. The
scheduler node that owns the job's partition finds it in the due index,
decides which fire times to create (misfire policy, window, smear), and
commits them in one transaction with its fencing token. Each run gets the
unique key `(job_id, scheduled_at)`. The run waits in the delayed heap
until its due time, then in its tenant's queue. A worker leases it with a
visibility timeout, heartbeats while running, applies the effect through
the execution record and acks. A failure schedules a retry with backoff;
the last failure moves it to the dead-letter queue.

### API design (summary)

Resource-oriented JSON over HTTP; the full reference is in [API](#api).

* `POST /v1/jobs` with an optional `Idempotency-Key` header (scoped by
  tenant): create a job. Replaying the key returns the same job with `200`
  and `Idempotent-Replayed: true`; the same key with a different body gets
  `422`.
* `GET /v1/jobs/{id}`, `POST /v1/jobs/{id}/pause`, `.../resume`,
  `DELETE /v1/jobs/{id}`: each change bumps the job's `version`.
* `GET /v1/jobs/{id}/runs` (history, newest first), `GET /v1/runs/{id}`,
  `POST /v1/runs/{id}/cancel`, `GET /v1/workflows/{id}`, `GET /v1/dlq`.
* `GET /v1/cron/next?expr=&tz=&after=&n=`: preview the next fire times,
  so a tenant can see what daylight saving does to their schedule before
  saving it.
* `GET /health`, `GET /stats`, `GET /metrics`, and for the lesson
  `POST /v1/admin/nodes/{id}/crash|restart` and `GET /v1/audit` (effects
  applied once or more).

### Data model

The tables `store.go` models, with their keys and the index each query
uses:

| table | key | other columns | used by |
| --- | --- | --- | --- |
| `jobs` | `job_id` | `tenant_id`, `partition = hash(job_id) % P`, spec, `version`, `paused`, `next_fire_at` | API, scheduler (version check on commit) |
| `jobs_by_idempotency` | `(tenant_id, idempotency_key)` | `job_id` | idempotent create |
| `due_index` | `(partition, due_minute, job_id)` | | scheduler: "what is due in my partitions" |
| `leases` | `partition` | `owner`, `token` (only ever grows), `expires_at` | scheduler ownership and fencing |
| `members` | `node` | `expires_at` | rendezvous hashing over live nodes |
| `runs` | `run_id`, UNIQUE `(job_id, scheduled_at, step)` | state, attempt, `due_at`, `planned_at`, `fired_by`, `fence_token`, `lease_token`, `visible_at`, `first_start` | history, dispatch, redelivery |
| `executions` | `idempotency_key = job_id@scheduled_at[/step]` | `run_id`, attempt, `applied_at` | exactly-once effects |
| `workflow_runs` | `workflow_run_id` | step states | DAG jobs |
| `dead_letters` | `run_id` | reason | operators |

The dispatch queue (ready runs by tenant, priority and planned time) and
the delayed heap (`due_at`) are indexes over `runs` in a SQL design
(`runs(state, tenant_id, priority, planned_at)` and `runs(state, due_at)`),
or a real queue at larger scale.

The in-memory store keeps the last 200 runs of each job. An older run that
has finished is forgotten together with its run key and its execution
record: no worker lease can reach it any more. Dead runs stay, because the
dead-letter queue shows them, and so do job definitions and their
idempotency keys. All of it is gone after a restart. A real deployment adds
a retention time for each of these tables (see
[Back-of-the-envelope](#back-of-the-envelope)).

## How it works

### Deep dive 1: the cron parser, time zones and daylight saving

`cron.go` parses 5-field (minute hour day-of-month month day-of-week) and
6-field (with seconds) expressions: lists, ranges, steps, names (`MON`,
`JAN`), `?`, `7` for Sunday, and `@daily`, `@hourly` and friends. Each field
becomes a bitset. The day rule follows Vixie cron: if both day fields are
restricted, a day matches if **either** matches (`0 0 13 * FRI` is "the 13th
or any Friday").

`Next(after, zone)` works in civil (wall-clock) time in the job's zone.
Between two clock changes wall time runs in step with real time, so it goes
from one change to the next and asks each stretch for its first matching
wall time: a job that fires every second costs the same on every day of the
year. Where two stretches meet, two cases need a rule:

* **The gap (spring forward).** In New York on 8 March 2026 the clock jumps
  from 02:00 to 03:00, so 02:30 does not exist. A job with a fixed hour
  (`30 2 * * *`) runs **once, at the end of the gap** (03:00 EDT). Skipping
  it would lose a daily run; running it "an hour early" would surprise
  people.
* **The overlap (fall back).** On 1 November 2026, 01:00 to 02:00 happens
  twice. A fixed-hour job (`30 1 * * *`) runs **at the first occurrence
  only** (01:30 EDT).
* **Interval jobs** (the hour field starts with `*`, like `0 * * * *` or
  `*/15 * * * *`) follow real time instead: no run in the gap, and both
  01:00s on the fall-back day. An hourly job runs 23 times on the 23-hour
  day and 25 times on the 25-hour day.

These are close to the rules cronie documents for clock changes of under
three hours, and the ones most people expect. One difference: cronie also
treats a job whose **minute** field starts with `*` as an interval job, so
`*/15 1 * * *` runs 8 times on New York's fall-back day there and 4 times
here. The zone database is embedded (`time/tzdata`) and the zone name
`Local` is refused, so results do not depend on the host.

### Deep dive 2: partitions, leases and the fencing token

Jobs are spread over P partitions by `hash(job_id) % P` (64 in the
simulation). Each partition is owned by one scheduler node at a time, by a
lease in the `leases` table:

1. Every node heartbeats into `members`. The preferred owner of a
   partition is chosen by **rendezvous hashing** over the live nodes, so
   when a node joins or leaves only the partitions that must move do move
   (14 of 64 when a fifth node joins, against 48 for `hash % N`).
2. A node acquires a free or expired lease and gets a **token**: a number
   the database only ever increases. It renews every TTL/3 and gives a
   partition up when the rebalance says another node should own it.
3. Every tick it reads its partitions' due jobs, plans the fires and
   commits each plan **with its token**. The commit is refused if a newer
   token exists for that partition (`ErrFenced`), and the node drops the
   partition at once.

Why the token matters: a node can stop for longer than its lease (a GC
pause, a frozen VM, a slow disk) and wake up still believing it owns the
partition. By then another node holds the lease and has fired the same
time. Without fencing the zombie's commit creates a second run.
`fencing_double_fire.json` replays exactly this: two runs and two effects
for 10:00:00 without any guard, one of each with the token.

Two more rules back the token up, because defence in depth is cheap here:

* **The unique run key** `(job_id, scheduled_at)` turns any second fire of
  the same time into a no-op, even from a node that somehow passes the
  token check.
* **The node decides with the database's clock**, not its own, and stops
  acting on a partition when less than a safety margin (TTL/5) of the
  lease is left by its own conservative count (lease start is taken
  **before** the renew call, so a slow database only makes the node more
  careful). A node whose clock runs 90 s fast would otherwise fire jobs
  90 s early (`TestRegression_ClockSkewFiresEarly`).

### Deep dive 3: at-least-once dispatch, exactly-once effects

Dispatch is at-least-once by design, because a worker can die at any
moment:

* `LeaseRun` hands a run to a worker with a **lease token** and a
  **visibility timeout**. The worker heartbeats every quarter of the
  visibility timeout; a run
  whose heartbeats stop becomes visible again and counts as a failed
  attempt.
* A late ack from a worker whose lease was taken over is refused
  (`ErrStaleLease`), so it cannot overwrite the newer attempt's result. Its
  effect is refused too: the run may already be dead or cancelled, and the
  API has said so.
* Failures retry after `Backoff.Delay(n)`: base 10 s doubling to a cap,
  with **full jitter** (a uniform delay between 0 and the ceiling). Without
  jitter, 1,000 jobs that failed together retry together: the
  `retry_herd_1000_failures` table shows 1,000 retries in one second
  without jitter, 217 with equal jitter and 112 with full jitter on the
  first retry.
* After `max_attempts` the run moves to the **dead-letter queue** with its
  last reason; an operator can inspect it at `GET /v1/dlq`. Dead does not
  prove that the effect never happened: the worker may have died after the
  effect on the last attempt. Look the key up in the execution record before
  you run such a job again, because a new job has a new key.
* A **timeout** per job cancels the worker's context; a run cancelled
  through the API is told at its next heartbeat, unless it finishes first.

The effect is where "exactly once" is made. Each run has an **idempotency
key**, `job_id@scheduled_at` (plus `/step` for workflow steps), the same for
every attempt and every redelivery. The worker applies its effect through
the **execution record**: the first attempt with that key records it and
applies the effect; any later attempt finds the record and skips it. In a
real system the record is written in the same transaction as the effect
(for example the payment row), or passed to the downstream API as its
idempotency key ([idempotency keys](../../patterns/idempotency-keys/)). In
the simulation, without the record, every crash between effect and ack
repeats the effect.

### Deep dive 4: misfires, herds and fairness

**Misfires.** A fire time is a misfire when the scheduler gets to it more
than a threshold after its planned time (60 s in the examples and the
simulation, 5 s in the server, `-misfire-threshold`): the scheduler was
down, or the job's partition had no owner. The job's misfire policy decides:

* `fire_once_now` (default): run the **latest** missed time once and drop
  the rest. Right for "refresh the report": one fresh run is what matters.
* `fire_all`: run every missed time. Right when each run stands for real
  work, like a billing period.
* `skip`: drop them all and wait for the next time (a one-off job has none,
  so it never runs).

A late run under the threshold is not a misfire; it simply runs late.

`MaxCatchUp` (1,000) bounds how many times one job gets in one tick, not the
catch-up: the job stays due, and the next ticks create the rest.

How `fire_all` runs its missed times depends on the concurrency policy:

* `forbid` (the default): one after another, oldest first. A missed time
  that meets an active run waits in line instead of being skipped, and so
  does every new fire time until the job is back on schedule. At most 100
  runs of a job wait in line (`CatchUpLine`); while the line is full the
  scheduler leaves the job alone and goes on when it is half empty, so
  nothing is lost (unless you pause the job: resume goes on from now). Pause
  and delete stop new fire times only: runs that already wait in line still
  run, unless you cancel them. A job whose run takes longer than its period
  never catches up this way: watch its lateness.
* `allow`: all of them at once, or spread by smearing (next).
* `replace`: each one cancels the one before, so only the newest completes.
  Do not combine it with `fire_all`.

**Smearing.** After an outage, catch-up runs would all be due at the
moment of recovery. With a smear window, each catch-up run gets its own
deterministic offset inside the window (a hash of the job id and the fire
time), so the recovery is a ramp, not a wall. High-priority jobs are never
smeared, and of runs that go one after another only the first is. The server
smears only when you start it with a window, for example `-smear 10m`. In
`misfire_and_catch_up.json` the peak queue after a one-hour outage drops from
3,428 to 468 runs and on-time runs' p99 lateness from 382 s to 82 s.

**Spread windows (the midnight herd).** Many daily jobs say "00:00" only
because someone had to pick a time. A job may declare a window (say 30
minutes); it then runs at `planned = nominal + hash(job id, nominal) mod
window`: the same offset for the same fire on every node and every retry,
and a different one each day (Jenkins's `H` syntax picks one fixed value per
job). Lateness is measured from the planned time, so these jobs stay "on
time" while the herd is spread over half an hour.

**Priorities, quotas and fair queuing.** Ready runs wait in one queue per
tenant, ordered by priority (high, normal, low), then planned time.
Between tenants the dispatcher uses **start-time fair queuing**: each
tenant has a virtual tag, the next run comes from the tenant with the
smallest tag, and serving it adds 1/weight. An idle tenant starts at the
current virtual time, so it cannot bank credit, and a tenant with 25,000
queued runs gets its share of the workers that become free, not all of them.
The share is counted in runs, not in worker time, and a running run is never
stopped: a tenant whose runs are long can still hold every worker when
nobody else is waiting, and the next tenant waits until one ends. For that
there is a per-tenant quota (off by default, `-tenant-max-running`, applied
by the fair queue only, not by FIFO), which caps how many of its runs may run
at once. Note that priority orders runs **within** a tenant; it does not let
one tenant jump another.

### Other parts

* **The due index** (`dueindex.go`). "What is due now?" is asked every
  tick. A naive scan of every job costs 100,000 reads a tick; the
  `due_index` table keyed by `(partition, due_minute)` reads only the
  current bucket (2,136 entries a tick in `due_index.json`); an in-memory
  heap reads 140 but lives in one process. Production schedulers usually
  combine both: read the next bucket from the database, keep it in a heap
  in the partition owner.
* **Concurrency policies** (the same three as Kubernetes CronJob).
  `forbid` records the new run as `skipped` if the previous run is still
  active (missed times of a `fire_all` job wait instead, see deep dive 4);
  `replace` cancels the previous run, which stops at its next heartbeat, so
  the two can overlap until then; `allow` runs both.
* **Workflows.** A job may be a DAG of at most 100 steps (`TopoOrder`
  rejects cycles, unknown and duplicate steps). The first steps start at the
  fire; a step starts when all its dependencies succeeded; a dead step marks
  everything downstream `upstream_failed`.
* **Consistency of the job row.** Pause, resume and delete bump the job's
  `version`; a fire committed from an older copy (a read replica, a plan
  made before the pause) is refused (`stale_job`). Without that check a job
  paused one second before 10:00 still fires from a lagging replica.

![Algorithms: the daylight saving table for New York and London; the double-fire sequence and the four guard combinations; retry timelines for flaky, poison, crash-before-ack, too-slow and cancelled jobs; entries examined per tick by the naive scan, heap, minute and second buckets](docs/algorithms.png)

*Every number in this image is read from the golden files in [tests/regression/golden](tests/regression/golden/).*

## Worked examples

Every example runs on a virtual clock with fixed seeds, so the output never
changes. `make demo` prints all of them and checks their headline claims;
`make golden` writes them to `tests/regression/golden/*.json`. The
snippets below are copied from those files.

### 1. Cron, time zones and daylight saving (`cron_and_dst.json`)

```json
{
  "expr": "30 2 * * *",
  "zone": "America/New_York",
  "next": [
    "2026-03-07 02:30 EST (07:30Z)",
    "2026-03-08 03:00 EDT (07:00Z)",
    "2026-03-09 02:30 EDT (06:30Z)"
  ],
  "note": "spring forward: 02:30 does not exist on 03-08, the run moves to 03:00, the end of the gap"
}
```

| zone, day | change | hours | hourly job | 02:30 job | 01:30 job |
| --- | --- | --- | --- | --- | --- |
| New York 2026-03-08 | spring forward 02:00 to 03:00 | 23 | 23 runs | 03:00 EDT | 01:30 EST |
| New York 2026-11-01 | fall back 02:00 to 01:00 | 25 | 25 runs | 02:30 EST | 01:30 EDT |
| London 2026-03-29 | spring forward 01:00 to 02:00 | 23 | 23 runs | 02:30 BST | 02:00 BST |
| London 2026-10-25 | fall back 02:00 to 01:00 | 25 | 25 runs | 02:30 GMT | 01:30 BST |

The parser also rejects bad input with a reason, for example
`cron "0 0 30 2 *": the cron expression never fires` (30 February).

### 2. The double fire and the fencing token (`fencing_double_fire.json`)

Two nodes, lease TTL 10 s. The owner of the partition reads the 10:00:00
fire, then pauses for 30 s.

| guards | runs for 10:00 | effects | the zombie's commit |
| --- | --- | --- | --- |
| none (no fencing, no run key, no execution record) | 2 | 2 | accepted: a second run for 10:00:00 |
| execution record only | 2 | 1 | accepted: a second run for 10:00:00 |
| unique run key only | 1 | 1 | duplicate suppressed by the unique run key |
| fencing token (all three) | 1 | 1 | rejected: fenced (stale token) |

```text
10:00:00 sched-1 reads job job-000001 due at 10:00:00 (token 1), then a 30 s stop-the-world pause starts
10:00:08 the lease of sched-1 (token 1) expires; sched-1 is still paused
10:00:10 sched-2 holds partition 6 with token 2
10:00:10 sched-2 fires 10:00:00 as run-0000001 with token 2
10:00:30 sched-1 wakes up and commits its plan with its old token: rejected: fenced (stale token)
```

### 3. Retries, timeouts, dead letters and exactly-once effects (`retries_and_exactly_once.json`)

Five one-off jobs due at 10:00:00, backoff 10 s doubling with full jitter,
visibility timeout 30 s:

| job | attempts (start to end) | final state | effects |
| --- | --- | --- | --- |
| flaky (fails twice) | error 10:00:00 to 10:00:01, error 10:00:06 to 10:00:07, ok 10:00:16 to 10:00:17 | succeeded | 1 |
| poison (always fails, max 3) | error 10:00:00 to 10:00:01, error 10:00:05 to 10:00:06, error 10:00:12 to 10:00:13 | dead (in the DLQ) | 0 |
| crash-before-ack | ok, then the crash 10:00:00 to 10:00:02, ok 10:00:32 to 10:00:34 | succeeded | 1 |
| too-slow (45 s, timeout 20 s, max 2) | timeout 10:00:00 to 10:00:20, timeout 10:00:27 to 10:00:47 | dead (in the DLQ) | 0 |
| cancelled through the API at 10:00:20 | cancelled 10:00:00 to 10:00:20 | cancelled | 0 |

The same crash-before-ack job **without the execution record** applies its
effect 2 times.

### 4. Misfire policies and the catch-up storm (`misfire_and_catch_up.json`)

A job every 15 minutes with concurrency `allow`; the only scheduler is down
from 10:07 to 11:08:

| policy | runs after recovery | missed times dropped |
| --- | --- | --- |
| `fire_once_now` | 11:00 (catch-up) | 3 |
| `fire_all` | 10:15, 10:30, 10:45, 11:00 (catch-up) | 0 |
| `skip` | none | 4 |

A run 40 s late (the scheduler was down 11:30:00 to 11:30:40) is under the
60 s threshold and runs as a normal late run under every policy.

With the default concurrency `forbid` and runs of 5 minutes, `fire_all` runs
the same four times one after another: 10:15 starts at 11:08, 10:30 at
11:13, 10:45 at 11:18 and 11:00 at 11:23. The 11:15 fire joins the line
behind them, and 11:30 starts 3 minutes late.

The storm: 3,000 jobs, every scheduler down from 10:00 to 11:00, capacity
about 600 runs a minute:

| smear | catch-up runs | peak queue | on-time runs p99 lateness |
| --- | --- | --- | --- |
| none | 2,960 | 3,428 | 382.0 s |
| 10 minutes | 2,960 | 468 | 81.8 s |

### 5. Fairness, the midnight herd and overlapping runs (`fairness_and_midnight.json`)

Tenant `bulk` enqueues 2,000 one-off jobs for 12:00:00; 9 small tenants
have 5 jobs each over the next 3 minutes; 10 workers, 1 s runs:

| dispatch | small tenants p99 lateness | bulk tenant p99 lateness |
| --- | --- | --- |
| FIFO | 170 s | 197 s |
| WFQ | 0 s | 201 s |
| WFQ + quota of 5 running per tenant | 0 s | 395 s |

3,000 daily jobs at 00:00 for 30 tenants, 300 of them "midnight sharp"
(priority high), 20 workers, 2 s runs (10 runs a second):

| flexible jobs' window | peak queue | strict p99 | flexible p99 against their planned time |
| --- | --- | --- | --- |
| none | 3,000 | 28 s | 296.0 s |
| 30 minutes | 300 | 28 s | 8.9 s |

300 strict runs at 10 runs a second need 30 s whatever the policy: that is
a capacity limit, and the answer to it is more workers at midnight, not a
smarter queue.

A job every minute whose run takes 150 s, from 10:00 to 10:04: `allow`
runs up to 3 at once, `forbid` runs 2 and records 3 as skipped, `replace`
cancels 4 and lets the last finish.

### 6. A DAG workflow (`workflow_dag.json`)

`extract -> (transform_a 60 s, transform_b 20 s) -> load -> report`, daily
at 02:00. Both transforms start at 02:00:30, `load` at 02:01:30 (after the
slower transform), `report` at 02:02:10. When `transform_b` always fails it
is dead after 2 attempts and `load` and `report` become
`upstream_failed`; the workflow run is `failed`.

### 7. Partitions and the stale read (`partitioning_and_consistency.json`)

64 partitions on 4 nodes: when a fifth node joins, `hash % N` moves 48
partitions and rendezvous hashing 14. For the 100,000 jobs of the day
simulation, the busiest partition holds 1.05 times the mean when
partitioned by job id (1.09 times for the midnight jobs alone), and 16.9
times when partitioned by tenant (the biggest tenant lands on one
partition). A job
paused while a fire was being planned: 1 run created after the pause
without the version check, 0 with it.

### 8. Finding due jobs (`due_index.json`)

100,000 jobs, 10 minutes of 1 s ticks:

| index | entries examined per tick | per due job |
| --- | --- | --- |
| naive scan of every job | 100,000 | 1,435.3 |
| min-heap (in memory) | 140.3 | 2 |
| minute buckets (`due_index` table) | 2,135.5 | 30.7 |
| second buckets | 70.7 | 1 |

## Real-world examples

Hedged, from public documentation; details change between versions.

* **cron** (Vixie cron, cronie): the 5-field syntax and the "either day
  field" rule come from here. Cronie's manual describes daylight saving
  rules close to this lesson's for changes of under three hours: jobs in
  skipped time run right after the change, jobs in repeated time do not run
  twice, and wildcard jobs (a `*` in the hour or minute field) follow real
  time. cron itself is one machine: no failover, no history, no retries.
* **Quartz** (Java): triggers with misfire instructions (fire once now, do
  nothing, ignore the misfire policy) and a misfire threshold (60 s by
  default); clustering through a shared JDBC job store that uses database
  row locks so that one node fires each trigger; `@DisallowConcurrentExecution`
  to forbid overlapping runs.
* **Apache Airflow**: DAGs of tasks on a schedule, a `catchup` flag that
  decides whether missed intervals run, `max_active_runs` per DAG, retries
  with exponential backoff per task. Since 2.0 several schedulers can run
  at once, coordinating through row-level locks in the metadata database.
* **Kubernetes CronJob**: `concurrencyPolicy` with `Allow`, `Forbid` and
  `Replace` (the same three as here), `startingDeadlineSeconds` as a
  misfire threshold, and a `timeZone` field. The controller documents that
  a job can occasionally run twice or not at all, so jobs should be
  idempotent.
* **Temporal**: schedules with overlap policies (skip, buffer one, buffer
  all, cancel or terminate the other, allow all), a catch-up window for
  missed actions and jitter to spread start times; each action starts a
  durable workflow.
* **Jenkins**: the `H` symbol in cron specs hashes the job name into the
  range: the idea of this lesson's spread windows, with one fixed value per
  job instead of one per fire.

## Trade-offs

| choice | gain | cost |
| --- | --- | --- |
| one database for jobs, leases, runs and the execution record | one transaction makes "fire with token + unique run + move next_fire" atomic | the database is the scaling limit and a single dependency (see 10x and 100x) |
| leases with fencing tokens instead of consensus per fire | a fire costs one database transaction; failover is automatic | failover waits up to a lease TTL; needs a store with linearizable compare-and-set |
| short lease TTL (1 s in the HTTP run, 10 s in the simulation) | fast failover | more renew traffic; a GC pause longer than the TTL costs a partition handover |
| at-least-once dispatch + execution record | simple workers, survives any crash | effects must go through the record (or a downstream idempotency key); the record must be kept as long as a retry can happen |
| fire_once_now as the default misfire policy | no storm after an outage | a run per missed interval is lost; jobs that need every interval must choose fire_all |
| spread windows | no midnight herd, fewer workers | runs start up to the window late in wall-clock terms; only for jobs that declare they can |
| weighted fair queuing between tenants | a burst hurts mostly its own tenant | a single-tenant burst drains no faster; priority works only within a tenant |
| minute buckets in the database | cheap, survives restarts, easy to partition | reads a whole bucket per tick; second-level precision needs finer buckets or an in-memory heap |
| partition by job id (not tenant) | even load even with one giant tenant | a tenant's jobs are spread over all nodes, so per-tenant limits are enforced at dispatch, not at fire |

## Back-of-the-envelope

For the simulated day: 100,000 job definitions, 382,000 due runs.

* **Runs per second**: 382,000 / 86,400 = 4.4 on average. The peak is set
  by the herds: 40% of all jobs are daily at 00:00, so 40,000 runs are due
  in the same second.
* **Workers**: with a mean run of about 2 s, the average load is 4.4 x 2 =
  8.8 busy workers (the simulation measures 4.5% of 200). Starting 40,000
  midnight runs within 60 s would need 40,000 / 60 x 2 = 1,333 workers;
  spreading 36,000 of them over a 30-minute window cuts the need to the
  4,000 strict runs in the first minute (133 workers) plus 20 a second for
  the rest (40 workers), about 175 workers. 200 workers take 6.7 minutes for the whole herd without
  windows (the simulation: strict p99 408 s).
* **Database writes**: about 5 per run (fire transaction, lease of the run,
  execution record, completion, plus the job's next fire time), so
  382,000 x 5 = 1.9 million a day, 22 a second on average and about 500 a
  second at the measured peak of 6,116 starts a minute. Leases add 64
  partitions / 3.3 s = 19 renewals a second, whatever the job count.
* **Due index reads**: minute buckets read 2,136 entries a tick for 100,000
  jobs, 184.5 million a day at 1 s ticks; second buckets 6.1 million.
* **Storage**: a run row of about 300 bytes is 115 MB a day of history; 30
  days is 3.4 GB. Execution records (about 100 bytes) are 38 MB a day and
  can expire once no retry can reach them (max attempts x max backoff,
  plus a margin: a week is plenty). The lesson's store keeps 200 runs per
  job instead of 30 days.
* **Failover**: lease TTL 10 s, renew every 3.3 s. A node looks for free
  leases only when it renews, so a crashed node's partitions fire again
  within TTL + TTL/3 plus a tick, about 14 s at worst: 12 s in the
  simulation. The server (TTL 1 s) needs at most about 1.4 s.

## Failure modes

* **Double fire**: a paused or partitioned scheduler commits after its
  lease expired. Prevented by fencing tokens, backed by the unique run key
  and the execution record. Detected by `scheduler_fire_rejected_total{reason="fenced"}`.
* **Lost fire**: a node dies after reading but before committing. Nothing
  was written, so the job is still due; the next owner fires it (late).
  Detected as lateness and failover time.
* **Repeated effect**: a worker dies between effect and ack. The run is
  redelivered; the execution record skips the effect. Detected by
  `effects_total{result="deduplicated"}`.
* **Poison job**: fails on every attempt and would retry forever. Capped
  by `max_attempts`, then the dead-letter queue.
* **Herds and storms**: midnight, the top of the hour, recovery after an
  outage, retries of a mass failure. Spread windows, smearing, misfire
  policies and jittered backoff.
* **Lost catch-up**: a `fire_all` job that forbids overlap could skip its own
  missed times. They wait in line and run one after another.
* **Noisy tenant**: one tenant's burst fills the queue: WFQ. One tenant's
  long runs hold the workers: the per-tenant quota.
* **A slow client or log reader**: whoever reads `/metrics` or the logs
  slowly must not stop the scheduler. The metrics are rendered into memory
  before the first byte is sent, the store writes its log lines after it
  releases its lock, and the server has read, write and idle timeouts.
* **DST surprises**: skipped or doubled runs on clock-change days. The
  resolution rules in deep dive 1, tests on both days in two zones.
* **Stale reads**: a fire planned from an old copy of the job (replica
  lag, a pause racing a fire). The version check on commit.

## Going deeper: running it at scale

![Job scheduler at scale: the one-day simulation table for four configurations; runs started per minute at midnight with and without spread windows; starts per minute after a one-hour scheduler outage with fire-all and with fire-once plus smearing; tenant fairness under FIFO, WFQ and quotas; partitions moved by modulo and rendezvous hashing](docs/scaling.png)

*Every number in this image is read from the golden files written by the simulation ([internal/sim](internal/sim/day.go)).*

### 1. Scaling and partitioning

* **Scheduler nodes** scale by partitions: P partitions over N nodes,
  P much larger than N so that ownership can move in small steps. With 64
  partitions on 4 nodes, rendezvous hashing gives 11, 16, 21 and 16
  partitions (uneven, because 64 is small); more partitions or weighted
  rendezvous even it out.
* **Partition by job id, not tenant.** By tenant, the busiest partition
  holds 16.9 times the mean number of jobs; by job id, 1.05 times (1.09
  times for the midnight jobs alone). Tenant
  fairness is then enforced where it matters, at dispatch.
* **Workers** are stateless and scale on queue depth and lateness
  ([auto-scaling](../../scalability/auto-scaling/)). Because the average
  load is 5% of the peak, scheduled scale-up a few minutes before 00:00 is
  worth more than reactive scaling.
* **The database** is partitioned by `partition` when one primary is not
  enough: every query of the scheduler and the fire transaction touch one
  partition only.

### 2. Consistency choices

* Fires, leases and the run key need **linearizable** reads and writes on
  the primary: a stale lease read is exactly the double-fire bug.
* The job row is read with its **version**, and the commit checks it, so
  job reads may come from a replica (`ReadReplica: true`) as long as the
  commit goes to the primary. `TestRegression_PausedJobFiredFromStaleReplica`
  shows the bug and the fix.
* Run history and metrics can be eventually consistent.
* Time comes from **one clock**, the database's, for every "is it due"
  decision; each node only uses its own clock to be conservative about
  its own lease.

### 3. Failure handling

| failure | detected | mitigation | test |
| --- | --- | --- | --- |
| scheduler node crash | its lease stops being renewed; `members` row expires | another node acquires the lease after the TTL and fires the due runs | `TestNodesSplitPartitionsAndTakeOverAfterACrash`, `TestEveryFireTimeFiresOnceAcrossAFailover`, `TestClusterFailsOverToAnotherNode`, real HTTP run |
| scheduler pause past its lease (zombie) | its commit carries an old token | fenced commit, unique run key, execution record | `TestZombieNodeIsFenced`, `TestRegression_ExpiredLeaseDoubleFire` |
| worker crash mid-job | no heartbeat within the visibility timeout | redelivery as a new attempt with backoff | `TestVisibilityTimeoutRedeliversAndTheLateWorkerIsIgnored` |
| worker crash after the effect, before the ack | same | redelivery; the execution record skips the effect | `TestRegression_RedeliveryAppliesEffectTwice`, `TestWorkerRunsRetriesAndTimesOut` |
| database slow | renew answers late; the node's own lease count runs out | the node stops firing within TTL/5 of its lease end | `TestSlowDatabaseStopsANodeNearTheEndOfItsLease` |
| database down | every call returns `ErrUnavailable` | nodes and workers do nothing; leases expire; runs fire late after recovery under the misfire policy | `TestDatabaseDownRejectsEverything`, misfire tests |
| clock skew on a node | (none needed) | due decisions use the database clock | `TestClockSkewFiresEarlyOnlyWithTheLocalClock`, `TestRegression_ClockSkewFiresEarly` |
| poison job | attempts reach max | dead-letter queue | `TestRetriesWithBackoffThenDeadLetter` |
| worker pause past its run lease | its lease token is stale | its effect and its ack are refused | `TestAWorkerThatLostItsLeaseCannotApplyTheEffect` |
| hung job | timeout | context cancelled, attempt counted as timeout | `TestWorkerRunsRetriesAndTimesOut` |
| one-hour scheduler outage | lateness, misfire counters | misfire policy, smearing, one-at-a-time catch-up under `forbid` | `TestMisfirePolicies`, `TestSmearSpreadsCatchUpRuns`, `TestRegression_CatchUpFloodsTheQueue`, `TestRegression_FireAllWithForbidRanOnlyTheOldestTime` |
| stale replica read | commit sees a newer version | `stale_job` rejection | `TestVersionCheckRejectsAPlanForAPausedJob` |

### 4. Observability

**The key SLI is lateness**: actual first start minus planned time
(`run_lateness_seconds`, a histogram with buckets from 10 ms to an hour,
because lateness spans far more orders of magnitude than request latency).
Retries do not reset it: it measures when the tenant's work began.

| SLI | metric | SLO (this design) |
| --- | --- | --- |
| lateness of ordinary runs | `run_lateness_seconds` p50, p95, p99 | p99 under 5 s, excluding a tenant's own burst over its share |
| lateness of midnight-sharp runs | the same, for high priority (needs a priority label, see below) | p99 under 60 s |
| missed runs | expected fire times minus runs minus misfire drops (a reconciler, see below) | 0 |
| duplicate effects | `effects_total{result="deduplicated"}` (should be rare), audit of applied counts | 0 applied twice |
| failure rate | `runs_finished_total{state="dead"}` / all finished | under 0.1% |
| failover | `partitions_owned` summed over owners | all partitions owned within 15 s |

What the lesson's metrics leave out: `run_lateness_seconds` has no labels, so
the high-priority row and "excluding a tenant's own burst" need a priority
label and a burst flag on it; `runs_finished_total` and `dead_letter_runs`
have no tenant, so an alert per tenant needs a bounded tenant label there.
Only `runs_started_total` has one: the first 200 tenants get a series each
and the rest count as `other`, because every label value is memory in the
server and in Prometheus, and tenant names come from clients. The reconciler
is not built either; the simulation makes the same check once, at the end of
the day.

Alerts: lateness p99 over 30 s for 5 minutes; `runs_queued` growing for 10
minutes; the sum of `partitions_owned` below P for 30 s; any
`scheduler_fire_rejected_total{reason="fenced"}` (a zombie happened: find
out why the node paused); `dead_letter_runs` rising;
`stale_completions_total` rising (visibility timeout too short for some
jobs).

Every API request is one JSON log line with `request_id` (from
`X-Request-Id`, or generated if that is missing or longer than 255 bytes),
`route`, `status`, `job_id` and `duration_ms`. `/health`, `/metrics` and
requests that match no route are not logged; the last are not counted in
`http_requests_total` either. Every run
event (succeeded, failed, timed out, lease lost) logs `job_id`, `run_id`,
`attempt` and `worker`. Job history is `GET /v1/jobs/{id}/runs`: every run
with its state, attempt, `fired_by`, `fence_token` and `lateness_ms`.

### 5. Load test

`make load-test` has two halves.

**One simulated day (virtual clock, deterministic).** 100,000 job
definitions for 100 tenants (4% at 00:00 sharp, 36% at 00:00 with a
30-minute window when windows are on, 19% daily, 1% daily 4-step
workflows, 8% hourly, 1% every 15 minutes, 6% one-off over the day, 25%
one-off from one tenant all at 13:00); 4 scheduler nodes, 64 partitions,
200 workers, runs of 0.2 to 15 s; 1% of attempts fail, 0.05% crash after
their effect. At 09:00 a scheduler reads its due jobs and pauses for 30 s
(lease TTL 10 s); from 14:00 to 15:00 every scheduler is down.

| configuration | due | once | fired twice | effect twice | dead | dropped | missing | on-time p95 | on-time p99 | strict 00:00 p99 | others at 13:00 p99 | peak queue |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| naive: FIFO, no windows, fire all missed | 382,000 | 381,856 | 0 | 0 | 144 | 0 | 0 | 243.0 s | 378.1 s | 408.5 s | 226.8 s | 39,314 |
| WFQ per tenant | 382,000 | 381,856 | 0 | 0 | 144 | 0 | 0 | 247.3 s | 391.5 s | 251.8 s | 3.0 s | 39,405 |
| recommended: WFQ, 30 min windows, smear 10 min, fire once | 382,000 | 378,865 | 0 | 0 | 144 | 2,991 | 0 | 68.9 s | 225.8 s | 49.4 s | 3.0 s | 24,550 |
| recommended without fencing and run key | 382,000 | 378,865 | 66 | 0 | 144 | 2,991 | 0 | 68.9 s | 225.8 s | 49.4 s | 3.0 s | 24,550 |

How to read it:

* Every due fire time was executed once, dead-lettered (the 0.05% of
  jobs that always fail) or dropped on purpose by `fire_once_now`; none is
  missing in any configuration, including across the zombie and the
  outage.
* Without fencing and the run key, the zombie at 09:00 fires **66 runs a
  second time**. The execution record still absorbs the 66 duplicate
  effects (248 deduplicated against 182), which is why defence in depth
  matters. With fencing, the zombie's 63 commits are refused.
* Every tenant is served in turn, and within a tenant midnight-sharp jobs
  have high priority, which FIFO ignores: that alone takes their p99 from
  408.5 s to 251.8 s. Windows take it from there to 49.4 s (4,000 runs at 100
  runs a second: the rest is capacity).
* WFQ takes the other tenants' p99 at 13:00 from 226.8 s to 3.0 s while
  one tenant enqueues 25,000 jobs. The on-time p99 stays high because the
  bulk tenant's own runs are in it (it waits behind itself, p99 262 s).
* Fire-once with smearing takes the p99 of the on-time runs in the first ten
  minutes after the outage from 118 s to 4 s.
* Workers are 4.5% busy on average and failover takes 12 s.

**The due index** (entries examined are deterministic; the microseconds
column is machine-dependent, from one run on a shared 4-core machine):

| index | due found | examined per tick | examined per due job | rows read per day | us per tick (this machine) |
| --- | --- | --- | --- | --- | --- |
| naive scan of every job | 41,802 | 100,000 | 1,435.3 | 8,640 M | 1,138 |
| min-heap (in memory) | 41,802 | 140.3 | 2.0 | 12.1 M | 109 |
| minute buckets (`due_index` table) | 41,802 | 2,135.5 | 30.7 | 184.5 M | 83 |
| second buckets | 41,802 | 70.7 | 1.0 | 6.1 M | 64 |

**Real HTTP run (wall clock).** The service on a random loopback port
with 3 scheduler nodes, 16 workers and 64 partitions (lease 1 s,
visibility timeout 1 s). 16 concurrent clients create 2,000 one-off jobs
due within 0.3 to 2 s (10% fail once, 3% "crash" after their effect, every
20th create is replayed with the same `Idempotency-Key`) and 10 cron jobs
fire every second for 6 s. They use `"concurrency": "allow"`: a failover
can take just over a second, one commit then catches up two seconds of the
same job, and `forbid` would skip the second (two seconds late is no misfire
in this run, so no misfire policy applies). A third of the way through,
`sched-1` is crashed through the admin API and restarted 1.5 s later. It
checks, and fails the command if any check fails: every one-off job has exactly one succeeded
run, every replay returned the same job, every cron second fired once with
no gap, every effect was applied once, no run started more than 5 s late,
and `/metrics` agrees with the client. One sample run, **machine-dependent**
(shared 4-core machine; it passed 10 times in a row):

```text
scheduler node sched-1 crashed through the admin API 0.04 s in (a third of the way through the creates), restarted 1.5 s later
partitions by owner: before map[sched-1:19 sched-2:18 sched-3:27], after the crash map[sched-2:28 sched-3:36]
check                                                                                        result
one-off jobs with exactly one succeeded run                                            2000 of 2000
idempotent create replays (same Idempotency-Key, same job)                               100 of 100
cron fires (gaps, duplicates)                                                             60 (0, 0)
effects applied / applied twice                                                            2060 / 0
retries (run_retries_total)                                                                     257
lateness p50 / p95 / p99 / max (ms)                         15.0 / 298.2 / 516.5 / 678.3 (bound 5s)
metrics agree (runs_finished_total succeeded)                                                  2060
speed (machine dependent): 4154 requests in 6.00 s, create phase 6320 req/s, create p50 0.53 ms, p95 13.13 ms, p99 22.91 ms
PASS: every due run executed exactly once, lateness within bound
```

The lateness tail (hundreds of milliseconds) is the failover: runs in
`sched-1`'s partitions wait for its 1 s lease to expire before another
node fires them. In 10 back-to-back runs every check passed; p99
lateness stayed between 0.52 and 0.65 s and the maximum under 0.92 s,
against the 5 s bound. The create rate varies a lot with what else the
shared machine is doing (from about 6,000 to 33,000 requests a second in
those runs).

### 6. Capacity planning

Size each part for its own peak:

* **Workers** for the herd you allow. Without windows: the 00:00 herd
  divided by the start deadline, times the mean run time (1,333 workers to
  start 40,000 two-second runs within a minute). With windows: the strict
  jobs plus the windowed jobs spread over the window. Schedule the
  scale-up before 00:00 and before known bursts.
* **Scheduler nodes** for the fire rate and the due-index reads, which
  are small: a node fires up to 10,000 runs a tick here. Keep N at least
  3 so one crash leaves two, and P at least 16 x N.
* **The database** for writes: about 5 per run at the peak start rate,
  plus lease renewals (P / (TTL/3) a second), plus history retention.
* **Lease TTL** as the trade between failover time (up to TTL + TTL/3 + a tick)
  and false failovers from GC pauses: measure the longest pause your
  runtime shows and stay well above it.
* **Execution records** for the retry horizon: max attempts x max backoff
  plus a margin.

### What changes at 10x and 100x

**10x (1 million jobs, about 4 million runs a day, 46 a second on
average).** The midnight herd is 400,000 runs, so windows stop being an
option and become the default for anything that does not declare a
deadline. Partitions go to 256 or more. The single primary sees about
230 writes a second on average and 5,000 at peaks: move dispatch out of the
database into a real queue or log (one topic partition per scheduler
partition), keep the execution record in a key-value store with a TTL,
and keep only fires and history in SQL. Each scheduler node loads the next
minute's bucket into an in-memory heap so it reads each row once.

**100x (10 million jobs, about 40 million runs a day, 460 a second on
average, tens of thousands a second at the top of the hour).** Split into
cells: each cell is its own database, scheduler nodes and worker pool,
and tenants are placed in cells (large tenants get their own). Within a
cell the database is sharded by partition. Identical schedules are
deduplicated ("every hour at :00" is one timer that fans out). Lateness
SLOs become per tier (sharp, windowed, best effort), and the misfire
reconciler runs per cell. A global control plane holds the job catalog
and the cell placement, never the fires.

## API

There is no login in this lesson. The tenant is whatever the body says, job
ids are counted up, and any caller can read, pause, cancel or delete any
job, read the dead letters of every tenant and crash scheduler nodes. A real
service takes the tenant from the caller's token, checks it on every id, and
puts `/v1/admin`, `/stats` and `/metrics` on an internal port.

| method and path | body or query | answer |
| --- | --- | --- |
| `POST /v1/jobs` | `JobRequest` (below), optional header `Idempotency-Key` | `201` with the job, or `200` and `Idempotent-Replayed: true` on a replay, `400` on validation errors, `413` over 1 MiB, `422` if the key was used for a different body |
| `GET /v1/jobs/{id}` | | the job (`next_fire`, `planned_next`, `version`, `partition`, `active_runs`) |
| `POST /v1/jobs/{id}/pause`, `/resume` | | the job with its new version |
| `DELETE /v1/jobs/{id}` | | the job, `deleted: true` |
| `GET /v1/jobs/{id}/runs?limit=` | `limit`: default 50, at most 200 | `{"job_id": ..., "runs": [...]}`, newest first |
| `GET /v1/runs/{id}` | | one run |
| `POST /v1/runs/{id}/cancel` | | `202`; a running run stops at its next heartbeat, unless it finishes first; `409` if already finished |
| `GET /v1/workflows/{id}` | | the workflow run and each step's state |
| `GET /v1/dlq` | | dead-lettered runs |
| `GET /v1/cron/next` | `expr`, `tz`, `after` (RFC 3339), `n` (default 5, at most 100) | the next `n` fire times in UTC and local time |
| `GET /v1/audit` | | effects applied once and more than once, runs by state (of the runs still kept), lateness percentiles |
| `POST /v1/admin/nodes/{id}/crash`, `/restart` | | for the lesson: stop or restart a scheduler node |
| `GET /health`, `GET /stats`, `GET /metrics` | | liveness, a JSON snapshot, Prometheus text |

`JobRequest` fields: `tenant`, `name`, and one of `cron` (5 or 6 fields)
with optional `time_zone`, or `run_at` (RFC 3339), or `run_in_ms` (a
one-off job with neither runs now); `priority` (`high`, `normal`, `low`),
`max_attempts`, `timeout_ms`, `concurrency` (`allow`, `forbid`, `replace`),
`misfire` (`fire_once_now`, `fire_all`, `skip`), `window_ms`, `workflow`
(a list of `{name, depends_on, work}`) and `work` (the lesson's stand-in
for real work: `duration_ms`, `fail_attempts`, `crash_attempts`,
`always_fail`). Unknown fields are rejected. Defaults: tenant `default`,
`time_zone` UTC, priority `normal`, `max_attempts` 3, `timeout_ms` 30000
(a longer run is stopped), concurrency `forbid`, misfire `fire_once_now`.
Limits: a name, tenant or step name has at most 128 bytes and no control
characters, a workflow at most 100 steps, a window at most 24 hours, every
other `_ms` value at most 100 years and none is negative, `run_at` lies
between 1970 and 2200, an `Idempotency-Key` has at most 255 bytes.

## How to run

Go 1.22 or newer, standard library only.

```bash
cd system-design/full-systems/job-scheduler
make test        # unit, integration (real HTTP on port 0) and regression tests, about 40 s
make demo        # every worked example, with its checks
make run         # the server on 127.0.0.1:18149 (Ctrl-C stops it)
make run-all     # the demo, then a smoke check against the server on 127.0.0.1:18149
make load-test   # one simulated day, the due-index table, a real HTTP run (about 30 s)
make golden      # regenerate tests/regression/golden/*.json after an intended change
```

With `make run` in another terminal:

```bash
# a cron job at 02:30 New York time, and its next runs across the DST change
curl -s -X POST localhost:18149/v1/jobs -H 'Idempotency-Key: nightly-1' \
  -d '{"tenant":"acme","name":"nightly","cron":"30 2 * * *","time_zone":"America/New_York"}'
curl -s 'localhost:18149/v1/cron/next?expr=30+2+*+*+*&tz=America/New_York&after=2026-03-07T00:00:00Z&n=3'

# a job every 2 seconds, then its history
curl -s -X POST localhost:18149/v1/jobs -d '{"tenant":"acme","name":"tick","cron":"*/2 * * * * *"}'
curl -s localhost:18149/v1/jobs/job-000002/runs

# a one-off job that fails once, then succeeds on the retry
curl -s -X POST localhost:18149/v1/jobs -d '{"tenant":"acme","name":"flaky","run_in_ms":500,"work":{"fail_attempts":1}}'

# crash a scheduler node and watch its partitions move
curl -s -X POST localhost:18149/v1/admin/nodes/sched-1/crash
curl -s localhost:18149/stats | head -40
curl -s localhost:18149/metrics | grep -E 'run_lateness_seconds_(sum|count)|partitions_owned|scheduler_fires_total'
```

## Tests

* **Unit tests** (next to the code, `go test ./...`): the cron parser and
  every DST rule in two zones, and `Next` against a brute-force walk in five
  (`cron_test.go`); the three due indexes agree and their costs
  (`dueindex_test.go`); partition spread, rendezvous movement and backoff
  bounds (`partition_test.go`); the store's fencing,
  run key, execution record, version check, idempotent create,
  validation, retries and DLQ, visibility timeout, heartbeats,
  cancellation, concurrency policies, quotas, WFQ against FIFO,
  priorities, workflows and an unavailable database (`store_test.go`);
  scheduler failover, every-fire-once across a crash, the fenced zombie,
  misfire policies, smearing, spread windows, clock skew and a slow
  database (`scheduler_test.go`); the catch-up of `fire_all` jobs that forbid
  overlap (order, the bounded line, cancels, workflows, random outages and
  failures), one catch-up run after a long outage and the limit of runs per
  tick (`catchup_test.go`); what the store must not do: wait for a slow
  scraper or log reader, grow without end, accept oversized input
  (`store_limits_test.go`); real goroutines for retries, timeouts,
  crash-after-effect, cancellation and cluster failover, and the metrics
  output (`runtime_test.go`).
* **Integration tests** (`tests/integration`, build tag `integration`):
  the whole service over real HTTP on port 0: health and metrics, the job
  lifecycle (pause stops fires, resume restarts them), idempotent create
  and validation errors, retries, dead letters and cancel, workflows, the
  DST preview, the admin crash moving partitions, JSON logs carrying
  `request_id` and `job_id`, and a short version of the real load run.
* **Regression tests** (`tests/regression`, build tag `regression`):
  `TestGoldenFiles` re-runs every worked example and the one-day
  simulation against the committed JSON, and named bug regressions, each
  showing the bug and the fix: `TestRegression_ExpiredLeaseDoubleFire`,
  `TestRegression_RedeliveryAppliesEffectTwice`,
  `TestRegression_PausedJobFiredFromStaleReplica`,
  `TestRegression_ClockSkewFiresEarly`,
  `TestRegression_ZeroPriorityMeantHigh` (priority's zero value used to
  mean high, which silently disabled smearing),
  `TestRegression_DSTSkippedAndDoubledDailyJob`,
  `TestRegression_CatchUpFloodsTheQueue`,
  `TestRegression_LoadRunSurvivesASlowFailover` (the load run's every-second
  jobs were skipped when a failover took more than a second), and
  `TestRegression_FireAllWithForbidRanOnlyTheOldestTime`.

Everything that involves time runs on an injected clock with fixed seeds,
except the runtime and HTTP tests, which assert outcomes and never speed.

## Further reading

* Martin Kleppmann, "How to do distributed locking" (2016): why a lease
  needs a fencing token.
* Google SRE book, chapter "Distributed Periodic Scheduling with Cron":
  the design of a distributed cron and its failure modes.
* Marc Brooker, "Exponential Backoff And Jitter" (AWS Architecture Blog,
  2015): full and equal jitter.
* Kubernetes documentation, "CronJob": concurrency policies, starting
  deadlines and time zones.
* Quartz Scheduler documentation: misfire instructions and clustering.
* Apache Airflow documentation: DAG runs, catchup and the scheduler.
* Temporal documentation, "Schedules": overlap policies, catch-up window
  and jitter.
* David G. Thaler and Chinya V. Ravishankar, "Using name-based mappings to
  increase hit rates" (1998): rendezvous (highest random weight) hashing.
* Pawan Goyal, Harrick Vin and Haichen Cheng, "Start-time fair queueing"
  (1996).
* `man 8 cron` (cronie): the daylight saving rules.

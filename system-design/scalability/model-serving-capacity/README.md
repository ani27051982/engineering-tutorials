# Model-serving capacity (Python)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/python--system-design-scalability-model-serving-capacity.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/python.yml)

Author: Animesh Kumar Dubey

A company offers a language model to its customers. Two requests arrive in the same second. One asks for a title of five words. The other one sends a whole book and wants a
summary. Both are "one request", and the second one costs a hundred times as much. Nobody knows how much exactly until the last word is written. The servers that do the work
are expensive, there are few of them, and a new one needs minutes before it can answer anything.

Most of what we know about growing a service assumes the opposite: servers that start in seconds and requests of similar cost. This lesson builds the system around a handful
of such servers and asks four questions. What should be limited, if not requests? How does one server work on forty answers at the same time? Which server gets the next
request? And how many servers must stand ready before they are needed? Every answer is measured, and next to it stands what the measurement does *not* show.

A few words are used on this whole page, and each means one thing:

| Word | Meaning here |
|---|---|
| **token** | the piece of text a model reads or writes. In this lesson one word is one token. Real models cut words into smaller pieces |
| **prompt** | everything the customer sends: instructions, the conversation so far, the question |
| **reading** | the model goes through the prompt before it can say anything. The literature calls it *prefill* |
| **writing** | the model makes the answer, one word after the other. In the literature: *decode* |
| **step** | one round of the server: it reads some prompt tokens, and writes one word for each answer that it is working on |
| **batch** | the requests that a server works on at the same time |
| **prompt memory** | what the server keeps of each prompt and answer while it writes, so that it need not read them again for every word. In the literature: *KV cache* |
| **cached beginning** | a prompt that begins like an earlier one finds that part in the memory and does not read it again (*prefix cache*) |
| **first word** | seconds from the question to the first word of the answer (*TTFT*, time to first token) |
| **time between words** | how long each further word takes, on average over one answer (*TPOT*, time per output token) |
| **p50, p95, p99** | of 100 values in order the 50th, the 95th and the 99th: half are at most p50, and 5 of 100 are above p95 |
| **useful** | a chat answer that is complete and kept both promises: first word within 2 s, and 100 ms between two words on average (*goodput* counts only these) |
| **chat, job** | a chat has a person in front of a screen. A job is batch work: it may wait, and is useful if it is done within an hour |

It uses ideas from other lessons and does not teach them again: [API gateway](../../patterns/api-gateway/) (the front door), [circuit breaker](../../patterns/circuit-breaker/)
(one for each server), [retry with backoff](../../patterns/retry-backoff/) (what a client does with a `Retry-After`) and [hot keys](../../caching-layers/hot-keys/) (a
beginning that everybody uses is one).

**How this differs from its neighbours.**

* [Auto-scaling](../auto-scaling/) adds and removes servers that are ready after about a minute, and compares signals such as processor, queue and requests in flight. Here a
  server needs four minutes, the GPU (the processor that such models run on) is "busy" in a quiet hour too, and the question becomes how many to keep in reserve.
* [Load balancing](../../load-balancing/) spreads requests of similar cost, so counting them is enough. Here a server that has the beginning of a prompt in its memory need not
  read it, and a server with a book in front of it is closed for seconds.
* [Rate limiting](../../rate-limiting/) builds the limiters. Here the unit changes: a limit in requests protects nobody (example 2), and what a request costs is known only
  when it is over.
* [Load shedding](../load-shedding/) decides whom to refuse when there is too much. Here that is the last step, after limits in tokens, a line that is fair between customers,
  and batch jobs that give way.

**What is real and what is simulated.** Real code: the gateway with logins and limits, the router with its line, scores and breakers, the scheduler of a model server, its
memory, the autoscaler, the usage log and the operators' door. In the running service they talk HTTP over loopback ports, and answers are streams unless a customer wants them
in one piece. **Simulated: the model.** No GPU is needed, and nothing is computed. A step takes as long as a formula says, and the "answer" is a row of made-up words like
`lela bata bave`. The numbers of that formula are round, plausible inputs. They were not measured on any machine. The weights (the numbers that a model consists of, many
gigabytes) are only a time to wait. Customers are invented, and come at random. Examples 1 to 11 and the day run the real classes on a virtual clock, with function calls
between them and without a network. Over HTTP run the failure tests ([test_failures.py](tests/integration/test_failures.py)), the service tests and the second part of the load
test.

![Customers send a chat or a batch job to the API gateway, which checks the signed login, takes tokens from the customer's limit and writes one line to the usage log. The gateway sends the signed question to the router, which has a fair waiting line and one breaker for each model server. Two kinds of servers, large-1 and small-1, each have a prompt memory of their own. A red line shows that another server goes on when one dies. Below, the operators' door and the autoscaler give orders to the fleet, which starts servers and loads their weights from a store. A table follows one server step by step while a question of 950 tokens joins an answer that is being written.](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`scalability_model_serving_capacity.py`](../../tools/diagrams/scalability_model_serving_capacity.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [inside the services](docs/lld.svg), [scaling](docs/scaling.svg), [deployment](docs/deployment.svg)). Every measured number in the images is read from the golden files, except in three small examples of the second picture: they run the lesson's own code.*

## The problem

1. **The price of a request is a secret until it ends.** In example 2 all four customers send 20 requests a minute. One of them asks for a hundred times as much as another,
   and a limit in requests sees no difference.
2. **Everybody shares every step.** A server writes one word for each answer, then the next one for each. If somebody's book is read in between, all others stand still. In
   example 4 that is four seconds, if the book is read at once.
3. **Memory fills up while the server works.** Every word that is written stays in the memory until its answer ends. A server that was half empty when it accepted a request
   can be full in the middle of the answer.
4. **Help comes late.** A new server needs a machine, then the weights, then a warm-up: four minutes here. A crowd does not wait.
5. **The usual gauge is stuck at the top.** One single request keeps the GPU busy. "Busy" says nothing about how much more it could do.
6. **A server takes its answers with it.** Forty people are in the middle of a sentence when it dies.

## When to use it, and when not to

Think about this when:

* you run a model on your own servers, or on servers that you rent by the hour;
* people wait for the answer and read it while it is being written;
* the requests of different customers have very different lengths, and one of them can fill a server;
* chats and batch jobs share the same expensive machines.

Do not bother, or not yet, when:

* **your use is low or comes in bursts.** Buy answers by the token from a provider. You then pay for what you use, and the spare servers are somebody else's problem. See the
  arithmetic [below](#when-not-to-run-your-own-servers);
* **nobody waits.** A nightly job over a million documents needs a queue and a full batch, and no score, no spare servers and no promises;
* **one server does it with room to spare, and a break of some minutes is fine.** Take a serving program that adds requests to its running batch, set a limit in tokens at the
  door, and stop there;
* **your answers are short and all alike**, for example a yes or no for each picture. Then ordinary [load balancing](../../load-balancing/) and
  [auto-scaling](../auto-scaling/) are enough.

### Requirements

Functional: a customer asks and reads the answer word by word. Operators see every server, order and retire them, change the limits of one customer, and switch the autoscaler.
Batch jobs use what the chats leave over. If a server dies, the answer goes on.

Non-functional (all checked in this lesson):

| Requirement | Target | Where |
|---|---|---|
| a request ends | exactly once, with an answer or one named reason | `test_every_history_comes_to_a_clean_end`, the real run |
| the words of an answer | each once and in order, also after a server has died | `test_a_server_dies_in_the_middle_of_its_answers`, the real run |
| useful answers on a day with a dead server and a flood | above 98% in each of the crowds that were tried | the day |
| prompt memory | never above its limit, and at the end nobody holds any of it | `test_every_history_comes_to_a_clean_end` |
| tokens that were reserved | always given back, whatever the end is | `test_the_limit_gets_back_what_was_not_used_whatever_the_end_is` |
| the prompt of somebody else | not to be seen, and not to be measured | `test_the_prompt_of_somebody_else_cannot_be_seen_and_not_be_measured` |
| chats beside jobs | jobs do not starve chats, and chats do not starve jobs | `test_jobs_never_starve_the_chats`, `test_chats_never_starve_the_jobs` |
| the autoscaler in the way of a request | never. If it is off, serving goes on | `test_the_autoscaler_is_down_that_day` |
| what headers say about priority or name | ignored | `test_headers_change_nothing` |

## Architecture

```mermaid
flowchart LR
    C[Customers<br/>read word by word] -->|signed login| G[API gateway<br/>login, tokens reserved,<br/>deadline, request id]
    subgraph SERVING["serving: the way of every request"]
        G -->|signed call| R[Router<br/>fair line, score, bounds,<br/>words already sent]
        R --> B[Breaker<br/>one for each server]
        B -->|signed call| M[Model servers large-1<br/>scheduler, running batch,<br/>prompt memory]
        B -->|no room after 1 s| S[Model server small-1<br/>the smaller model]
        M -. "answers, word by word" .-> R
        R -. "stream" .-> G
    end
    M & S -->|a report every half second| R
    subgraph BESIDE["beside: no request waits for this"]
        W[(Weights store)]
        U[(Usage log<br/>counts, never text)]
        A[Autoscaler<br/>signal, target, spare]
        D[Admin API<br/>roles, audit]
    end
    G -->|one line for each request| U
    W -->|weights, at every start| M & S
    R -->|requests inside| A -->|order, retire| M
    A -->|replace a dead one| S
    O[Operators] -->|own login| D
    D -->|order, retire| M & S
    D -->|limits| G
    D -->|on, off| A
```

### Where things are

| File | What it holds |
|---|---|
| [settings.py](serving/settings.py) | **the numbers of servers, limits and promises.** Put your own in here |
| [engine.py](serving/engine.py), [memory.py](serving/memory.py) | one model server: the step, who joins, who is put back; blocks that are shared, kept and thrown away |
| [prompts.py](serving/prompts.py) | prompts as tokens, and the names of their blocks |
| [router.py](serving/router.py), [line.py](serving/line.py), [breaker.py](serving/breaker.py) | which server, who is next, and what if one dies |
| [gateway.py](serving/gateway.py), [limits.py](serving/limits.py), [usage.py](serving/usage.py) | how much a customer may ask for, one end for each request, and what it cost |
| [fleet.py](serving/fleet.py), [autoscaler.py](serving/autoscaler.py) | servers that need minutes to start, and when to order them |
| [formulas.py](serving/formulas.py) | capacity on paper |
| [loop.py](serving/loop.py) | the clock: moved by a simulation, by a test, or by the real time |
| [keys.py](serving/keys.py), [doors.py](serving/doors.py), [live.py](serving/live.py) | logins and signed calls; what each service answers; real ports |
| [admin.py](serving/admin.py), [metrics.py](serving/metrics.py) | the operators' door, and the Prometheus text |
| [system.py](serving/system.py), [server.py](serving/server.py), [client.py](serving/client.py), [sample.py](serving/sample.py) | everything in one process; `make run`; a client that reads a stream; the shortest program |
| [sim/](serving/sim), [scenarios.py](serving/scenarios.py), [tables.py](serving/tables.py), [demo.py](serving/demo.py), [loadtest.py](serving/loadtest.py) | the experiments, their tables, what this page claims about them, and the load test |

## How it works

### The way of one request

1. The **gateway** reads the login. It says who this is and whether they may ask for chats. It counts the words of the prompt, adds the largest answer that the customer
   allows, and takes both from the customer's tokens for this minute. If they are not there, the answer is 429 with a `Retry-After`.
2. The **router** puts the request into a line in front of all servers. As soon as some server has a place for it, the router gives each of these servers a score and sends the
   request to the best one.
3. The **model server** lets it join its batch between two steps, if the memory has room. It reads the prompt, in pieces if it is long, and then writes one word in every step.
4. Each **word** travels back at once: server, router, gateway, customer. The router keeps a copy of all words so far.
5. At the end the gateway **settles**: the limit gets back what was not used, and the usage log gets one line with counts.

When the customer closes the connection, each service tells the next one. The news needs less than a second for the three hops. Then the server stops at the end of the step
that is running, and the memory is free (`test_a_customer_hangs_up_in_the_middle_and_the_server_stops_at_the_next_step`). They pay for the prompt and for what was written
until then. Otherwise leaving would be a way to use servers for free.

### The model of a server

A server knows only one thing: the step. One step reads some prompt tokens and writes one word for everybody who has read to the end.

```text
step time = F + R * tokens read + W * words written
```

| | large-1 | small-1 | What it is |
|---|---|---|---|
| `F` | 20 ms | 8 ms | the fixed part. Every step has it, however little is in it |
| `R` | 0.2 ms | 0.04 ms | for each prompt token: 5,000 and 25,000 a second |
| `W` | 1 ms | 0.2 ms | for each answer in the batch |
| memory | 60,000 tokens | 120,000 tokens | each request holds its prompt and what it has written so far |
| start | 60 + 150 + 30 = 240 s | 30 + 20 + 10 = 60 s | get a machine, load the weights, get warm |
| price | $4 an hour | $1 an hour | paid from the order on, also while it starts |

**All of these are inputs.** They are round, and nobody has measured them on a GPU. Put the numbers of your own servers into [settings.py](serving/settings.py) and run the
examples again. Some claims on this page may then not hold, and the program will say which.

Four rules follow from "everything happens between two steps":

* **Alone, a request is slow and cheap to predict.** The first word comes after `F + R*P + W` for a prompt of `P` tokens, each other word after `F + W`: 21 ms.
* **Company is nearly free, up to a point.** A step for 32 answers takes 52 ms and not 32 x 21. That is why servers use batches.
* **Reading is what hurts the others.** 1,000 tokens add 200 ms to a step, and everybody in the batch waits.
* **The last token of a prompt is always read**, even if everything before it is cached, because the first word comes out of that reading.

On paper, for a server that gets `x` requests a second with `P` tokens to read and `A` words to write on average:

```text
work        u = x * (R*P + W*A)           share of the time that is not the fixed part of a step
step        s = F / (1 - u)               the time between two words
writing     n = x * A * s                 answers that are being written at the same time
one place   m = E[P*A + A*A/2] / E[A]     tokens that one of them holds, on average over time (E is an average over all requests)
```

The last line looks odd. Long answers stay in the batch for longer, so whoever looks into the batch meets more of them than the average request suggests. The three limits of a
server follow: the step reaches the promise, the memory is full, or the batch is full. The lowest rate counts. Example 11 compares all of this with the simulation. For a
steady rate the step is within 3% of the formula, once the formula gets the rate that the crowd really had (`test_a_server_at_a_steady_rate_is_what_the_formula_says`).

### The batch

There are three ways to use a server:

* **one at a time**: whoever comes second waits for the whole first answer;
* **fixed batches**: collect some requests, work on them, and take the next ones when the slowest has ended. Places of those who are finished stay empty;
* **a running batch**: after every step whoever is finished leaves, and whoever waits may join.

The third one is what serving programs do today. Example 3 measures the difference.

A step must not read too much, or everybody waits. So it reads **only what fits into 100 ms** beside the words (`_share` in [engine.py](serving/engine.py)), but never less
than one block of 100 tokens, or a full batch would never read. Half of that goes to the one who came first, so that a book is not overtaken for ever. The rest goes to the
shortest prompts. The limit is a budget and no guarantee: whoever finishes reading gets a first word in the same step, and each of these costs one more millisecond. Usually
that is one or two. Forty-eight prompts of 8 tokens in the same instant made one step of 145 ms.

![Six panels. A fixed batch of three with empty places against a running batch. Useful words a second, which peak at a batch of 56. A long prompt read in pieces: shorter pauses for the others, a later first word for itself. A memory that fills up until the answer that came last is put back. The router's three marks for four servers, where the best mark that still has a place wins. Limits in requests and in tokens for customers of very different size: only tokens that are taken at the door keep more than 90% of the others' answers useful.](docs/algorithms.png)

### The prompt memory

Three kinds of tokens lie in it ([memory.py](serving/memory.py)): private ones (an unfinished piece of a prompt, the words written so far), blocks of 100 tokens that several
requests use together, and blocks that nobody uses now and that are kept because there is room. The last kind goes first when somebody needs the place, the one that was not
used for the longest time in front.

Who joins must leave 10% of the memory free, unless the server is empty. That is the room in which the others grow. If the memory is full all the same, somebody **has to leave
the batch** and is read again later: batch jobs first, then the one who came last. The words that were written are not lost. They are read like a prompt, which is much quicker
than writing them was. The other known way is to copy the memory of that request to the main memory of the machine and back. This lesson does not have it.

### Cached beginnings, and who may share them

Each block has a name: a hash over the customer, the name of the block before it, and its own words ([prompts.py](serving/prompts.py)). Three things follow:

* Two prompts share the whole blocks at the beginning that they have in common. One different word at the top, for example the time of day, and its block and all blocks after
  it have other names.
* The same words from another customer have other names. They are not found, and not quicker.
* Only a beginning that the operators have **published** has names without a customer. It holds nothing private, and a server that has read it need not read it again for
  anybody, for as long as it is kept.

### Choosing a server

The router gives each server three marks between 0 and 1, and adds them up:

| Mark | Is 1 when | Weight |
|---|---|---|
| queue: `1 / (1 + requests waiting + seconds of unread prompts)` | nothing waits | 1 |
| memory: `(free - new tokens) / memory` | all of it is free | 1 |
| beginning: `known tokens / tokens of the prompt` | nearly everything is cached | 2 |

Around the score there are bounds, for the moments in which a score alone goes wrong (examples 6 and 10). A server gets at most four chats and one job that still wait for
their first word, and of all these at most one with more than 4,000 new tokens. Everybody else stays in **one line in front of all servers**. There the next free place can go
to the right request, and nobody stands behind the wrong door.

The line is **fair between customers**, not between requests. It keeps an account of the work that the servers have done for each customer (a prompt token counts 1, a written
word 9), and the next one comes from the customer with the lowest account. Chats go before jobs, but if a job waits, every tenth place is for a job.

Over a network the router does not see the servers. It gets a report from each one every half second in `make run`. Between two reports it adds what it has sent itself.
Example 6 shows what that is worth.

### When a server dies

The router has the prompt and every word that it has passed on. It sends both to another server **with the same model**, which reads them and goes on with the next word. The
customer sees one stream with a pause in it. Each word carries its number, so a word that comes twice or is missing ends the work of that server and not of the answer. An
answer may move twice. If it is lost once more it ends with `interrupted`: some prompts kill every server they are given to.

If it is switched on (`smaller_after`), a chat that still stands in the line after a second is given to the smaller model. The answer names the model that has written it, and
a customer can refuse (`"or_smaller": false`). An answer that has begun never changes the model.

### Ordering servers

The autoscaler looks every 15 seconds. It reads one signal, by default the requests inside (waiting or running) for each server, divides by what one server does well (18), and
adds the servers in reserve. Too few: it orders all missing ones at once. Too many for five minutes: it lets one go, and the next one a minute later. Whoever goes gets nothing
new and finishes its answers, for ten minutes at most.

No request ever waits for the autoscaler. If it is dead or switched off, the servers that are there go on.

![The classes of the gateway, the router and the model server with their files, methods and data. Numbers 1 to 26 follow one question in, and its words and its end back out, up to the settled limit and the line in the usage log. Below, letters a to h show how servers come and go: one look of the autoscaler, the fleet, the weights store, a new server that is added to the router, and one that is gone. The operators' door can order and retire servers, set limits and switch the autoscaler. Each call is explained in a list.](docs/lld.png)

### One clock, moved by hand

No service reads the time or sleeps. Each says "do this at time t" to one clock ([loop.py](serving/loop.py)). A simulation jumps from event to event: six hours with four
crowds take minutes. A test over real HTTP moves the clock in steps, and before each step it waits until every message that is on its way has been read. So no test depends on
how fast the machine is. `make run` lets the same clock follow the real time.

## Worked examples

Eleven examples and one day. `make examples` computes and prints the eleven, and checks 63 claims about them. The day belongs to `make load-test`. Each has a golden file (results that were saved once, and that every test run compares with) in
[tests/regression/golden](tests/regression/golden). How fast a machine is changes nothing: time is a number in the program, and every random choice has a seed. Most numbers
are the median of four different crowds (seeds 1 to 4). Where crowds differ a lot, the lowest and the highest one stand beside it. With only four crowds, a difference that is
smaller than their spread is no result.

Unless an example says otherwise, the server is `large-1`, a chat has 1,000 tokens of prompt and 250 words of answer on average, both with a few very long ones, and people
come at random times.

### 1. One request from the door to the log (`one_request.json`, `front_door.json`)

One server, and each customer may use 20,000 tokens a minute. Noor is being answered. Mia sends 950 tokens and allows 500 words. These are the steps of the server until the
answer is complete (the nine rows from 312 to 488 ms are left out: each is like the one before, with two tokens more):

| Since Mia asked | The step took | Read for Mia | One word for | Tokens in use | In the memory, with kept blocks |
|---|---|---|---|---|---|
| 14 ms | 21 ms |  | noor | 114 | 114 |
| 113 ms | 99 ms | 390 | noor | 1,065 | 1,065 |
| 212 ms | 99 ms | 390 | noor | 1,066 | 1,066 |
| 268 ms | 56 ms | 170 | noor, mia | 1,068 | 1,068 |
| 290 ms | 22 ms |  | noor, mia | 1,070 | 1,070 |
| 510 ms | 22 ms |  | noor, mia | 1,090 | 1,090 |
| 531 ms | 21 ms |  | noor | 129 | 1,029 |
| 552 ms | 21 ms |  | noor | 130 | 1,030 |

The rows show the whole machine. Three steps read the prompt of Mia in pieces of 390, 390 and 170 tokens, and each takes at most 100 ms, so Noor goes on getting a word. The
first word for Mia comes out of the third piece. From then on every step writes two words. Then Mia is done, and what only this request held is gone. The last column stays
high: 900 tokens are kept, because nobody needs the room.

The limiter took the prompt and the largest answer, 1,450 tokens. Mia has used 962. The difference comes back:

| When | Tokens that Mia may still ask for |
|---|---|
| before | 20,000 |
| after the question | 18,550 |
| at the end, with 170 that the time has brought | 19,208 |

This is the line in the usage log. There is no word of the prompt in it:

| Prompt | Read | Cached | Written | Taken at the door | Used | First word | End |
|---|---|---|---|---|---|---|---|
| 950 | 950 | 0 | 12 | 1,450 | 962 | 0.268 s | 0.51 s |

Mia's next question contains the first one and its answer, 972 tokens. 900 of them are cached, so 72 are read. And then the requests that should not get through, or not as
they wish:

| Who | Sends | Status | Answer |
|---|---|---|---|
| nobody | a question without a login | 401 | `login` |
| mia | a login that ended a second ago | 401 | `login_expired` |
| mia | a login for batch work, changed to one for chats | 401 | `login` |
| mia | a job, with the headers X-Priority: chat and X-Customer: noor | 200 | `stop`; in the log as mia, job |
| mia | a prompt of 58,001 tokens and up to 2,000 words | 413 | `too_long` |
| mia | 19,000 tokens and up to 2,000 words, with a limit of 20,000 a minute | 413 | `larger_than_limit` |
| mia | a sixth question while five are running | 429 | `running_limit`; retry after 1 s |
| mia | a third question of 8,000 tokens and up to 1,500 words in the same second | 429 | `token_limit`; retry after 26 s |
| mia | a prompt of 603 tokens | 200 | `stop`; 0 tokens cached, first word after 162 ms |
| mia | the same again | 200 | `stop`; 600 tokens cached, first word after 22 ms |
| noor | word for word the same prompt as mia | 200 | `stop`; 0 tokens cached, first word after 162 ms |
| mia | a question after the published beginning of 300 tokens | 200 | `stop`; 0 tokens cached |
| noor | a question after the published beginning of 300 tokens | 200 | `stop`; 300 tokens cached |
| inside the network | work for a model server, unsigned | 401 | `unsigned` |

Look at the three rows with 603 tokens. Mia asks twice: 162 ms, then 22. Noor sends the same words and waits 162 ms, as if nobody had ever sent them. From the time alone Noor
cannot find out what Mia has asked.

**What this does not show:** the network. It takes no time here. And a real answer is not the same twice.

### 2. What should be limited? (`limits.json`)

One server, first come, first served, for 20 minutes. Four customers, and each sends 20 requests a minute: two bots with 150 tokens a request, a person with 1,250, and
somebody with reports of 15,000 tokens, who sends forty at once every second minute.

| Limit for each customer | Bots (150 tokens each): useful | answered | first word p95, of those who got one | Person (1,250): useful | answered | first word p95, of those who got one | Reports (15,000): answered | Tokens a minute for reports |
|---|---|---|---|---|---|---|---|---|
| none | 0% | 20.3% | 590.8 s | 0% | 17.5% | 590.6 s | 9.7% | 29,166.7 |
| 20 requests a minute | 0% | 37.4% | 534 s | 0% | 34.5% | 538.5 s | 15.2% | 45,416.7 |
| 40,000 tokens a minute, counted afterwards | 29% | 55.7% | 434.2 s | 22.1% | 46.8% | 436.1 s | 4.3% | 12,916.7 |
| 40,000 tokens a minute, reserved | 95.1% | 100% | 1.7 s | 94.8% | 99.3% | 1.6 s | 5% | 15,000 |
| 4 at a time | 59.1% | 69.8% | 42.8 s | 45.3% | 55.2% | 42.9 s | 10% | 30,000 |
| 2 at a time | 88.8% | 92.1% | 0.2 s | 53.5% | 55.4% | 0.4 s | 5% | 15,000 |

* **Without a limit, and with 20 requests a minute, nobody gets anything useful.** On average all four keep the limit in requests. It refuses half of each burst of reports,
  and the twenty that are left are still 300,000 tokens. It does not see that one customer asks for a hundred times as much as another.
* **Tokens, counted when the answer has ended, come too late.** Forty reports arrive in one second, and all of them are let in, because nothing has been counted yet. After
  that the customer owes so much that the next bursts are refused as a whole, but the harm is done.
* **Tokens, reserved at the door, work**: 95% of the bots' and of the person's answers are useful. The reports get one in twenty through. Forty come in one second, each takes
  15,500 tokens at the door, and the limit is a bucket that holds one minute's worth and fills evenly: a full one, 40,000, holds two of them. Sent evenly, about one in eight would get through (a run of its own).
* **A limit on what is running** is simple and rough. With 2 at a time the server is quick, but the person is refused nearly half of the time, although they ask nothing
  unusual.

Read each "first word p95" beside "answered": it counts only those who got a word.

Reserving has a price, and it is the guess. One customer who always wants three times the limit of 20,000 tokens a minute. The answers have 250 words on average, whatever the
customer allows:

| Taken for the answer at the door | Of the limit used | Running at a time, most | Tokens used beyond the limit, most | Refused |
|---|---|---|---|---|
| the largest answer: 2,000 words | 98.7% | 5.5 | 0 | 55.5% |
| the largest answer: 8,000 words | 88.2% | 3 | 0 | 64% |
| the largest answer: 16,000 words | 50.3% | 1 | 0 | 78.4% |
| a guess of 1,000 words | 99.1% | 8 | 0 | 51.9% |
| a guess of 500 words | 99.4% | 8.5 | 488 | 48.9% |
| a guess of 250 words | 99.4% | 8.5 | 646.5 | 47.7% |
| nothing, counted afterwards | 99.7% | 11.5 | 14,944.5 | 63.6% |

Whoever allows 16,000 words for an answer of 250 gets one request at a time and half of the limit. Up to 2,000 words, a tenth of the limit, the reserve costs next to nothing.
Without a reserve the limit is overdrawn by nearly 15,000 tokens, three quarters of a minute's worth.

**What this does not show:** which limit is right for you. And here a prompt token and a word count the same, although a word is more work for the server
([limits](#limits-of-this-model)).

### 3. The batch (`running_batch.json`)

One server and short questions, 300 tokens of prompt and 250 words of answer on average. On the left 200 requests are there at once. On the right they come one by one:

| The server takes | 200 requests at once: done after | Words/s | Tokens/s | 0.6 requests/s: useful | first word p95 | 1.5 requests/s: useful | first word p95 |
|---|---|---|---|---|---|---|---|
| one at a time | 1,000 s | 47 | 105 | 0% | 796.63 s | 0% | 1,037.64 s |
| fixed batches of 16 | 253 s | 186 | 414 | 8.2% | 28.5 s | 0% | 522.76 s |
| fixed batches of 32 | 173 s | 271 | 605 | 11.1% | 23.6 s | 0% | 255.44 s |
| running batch, up to 16 | 123 s | 384 | 855 | 100% | 0.19 s | 71.3% | 6 s |
| running batch, up to 32 | 94 s | 500 | 1114 | 100% | 0.19 s | 100% | 0.24 s |

The running batch of 32 writes ten times as many words as one at a time, and nearly twice as many as fixed batches of 32. At 0.6 requests a second fixed batches serve hardly
anybody well: whoever comes just after a batch has begun waits for its slowest answer.

So make the batch as large as possible? More people than the server can serve come now, three a second, and whoever sees no word after 2 s leaves:

| Largest batch | One step | Formula, nobody reads | Words/s | Formula | Useful words/s (lowest to highest seed) | The same, a step reads what fits into 100 ms | Useful if 120 ms a word are promised | The same, a step reads what fits into 100 ms |
|---|---|---|---|---|---|---|---|---|
| 4 | 25 ms | 24 ms | 160 | 167 | 160 (159 to 161) | 159 | 160 | 159 |
| 8 | 30 ms | 28 ms | 264 | 286 | 264 (263 to 267) | 266 | 264 | 266 |
| 16 | 40 ms | 36 ms | 398 | 444 | 398 (393 to 402) | 399 | 398 | 399 |
| 32 | 59 ms | 52 ms | 531 | 615 | 531 (529 to 535) | 532 | 531 | 532 |
| 48 | 78 ms | 68 ms | 592 | 706 | 592 (588 to 603) | 595 | 592 | 595 |
| 56 | 86 ms | 76 ms | 615 | 737 | 614 (608 to 620) | 615 | 615 | 615 |
| 64 | 94 ms | 84 ms | 632 | 762 | 484 (457 to 497) | 626 | 631 | 629 |
| 80 | 109 ms | 100 ms | 655 | 800 | 31 (2 to 47) | 249 | 559 | 646 |
| 128 | 125 ms | 148 ms | 684 | 865 | 12 (0 to 34) | 223 | 91 | 636 |

The words go on growing with the batch. The *useful* words do not. They peak at 56, and at 80 hardly any answer keeps its promise: every step writes 80 words and reads for
newcomers as well, which makes 109 ms a word. A batch that is too large serves everybody badly at the same time.

**What decides this is the promise.** With 120 ms between two words instead of 100, the best batch is 64 (the last but one column). With the limit on the length of a step,
batches up to 64 are safe. Larger ones are not: at 80 the words alone take 100 ms.

**What this does not show:** the curve of a real GPU. The peak follows from `F`, `R`, `W`, the length of the prompts and the promise. Measure your own. A batch of 128 is never
full here: on average 85 are in it, so its step is shorter than the formula says. And the whole first table is one crowd, not four.

### 4. One long prompt stops everybody (`long_prompts.json`)

Twenty people are being answered. Somebody sends 20,000 tokens. Nobody else comes:

| Tokens read in one step | Steps | Longest pause of the others: formula | Measured | First word of the long one: formula | Measured |
|---|---|---|---|---|---|
| everything | 1 | 4,041 ms | 4,041 ms | 4.04 s | 4.06 s |
| 2,000 | 10 | 441 ms | 441 ms | 4.4 s | 4.42 s |
| 1,000 | 20 | 241 ms | 241 ms | 4.8 s | 4.81 s |
| 500 | 40 | 141 ms | 141 ms | 5.6 s | 5.64 s |
| 200 | 100 | 81 ms | 81 ms | 8.0 s | 8.02 s |
| 100 | 200 | 61 ms | 61 ms | 12.0 s | 12.01 s |

Read at once, the book makes all others wait for four seconds in the middle of a sentence. In pieces of 500 it is 141 ms a word for a while, and the book itself waits 1.6 s
longer, because every piece pays for the fixed part of a step, and for the words of the others, again.

So reading in pieces is the cure? Only for those who are being answered already. Now 0.8 chats a second come (300 tokens of prompt here), and a document of 15,000 tokens every
20 seconds:

| Who reads | Tokens in one step | Chats that stood still for 0.5 s | Chats: first word p95 | Chats: useful | Documents: first word p50 |
|---|---|---|---|---|---|
| first come, first served | everything | 26.8% | 2.94 s | 90.95% | 3.1 s |
| first come, first served | 2,000 | 0% | 2.94 s | 90.7% | 3.44 s |
| first come, first served | 1,000 | 0% | 3.18 s | 89.85% | 3.64 s |
| first come, first served | 500 | 0% | 3.85 s | 88.55% | 4 s |
| first come, first served | 200 | 0% | 6.25 s | 80.8% | 5.28 s |
| first come, first served | 100 | 0% | 11.5 s | 70.45% | 7.33 s |
| half for the first, the rest for the shortest | everything | 26.8% | 2.94 s | 90.95% | 3.1 s |
| half for the first, the rest for the shortest | 2,000 | 0% | 0.75 s | 98.25% | 3.51 s |
| half for the first, the rest for the shortest | 1,000 | 0% | 0.48 s | 97.95% | 3.77 s |
| half for the first, the rest for the shortest | 500 | 0% | 0.47 s | 97.65% | 4.3 s |
| half for the first, the rest for the shortest | 200 | 0% | 0.61 s | 97.85% | 5.79 s |
| half for the first, the rest for the shortest | 100 | 0% | 2.01 s | 95.75% | 8.72 s |

* In pieces, nobody stands still for half a second any more. That is true in every row but the ones that read everything at once.
* **Pieces alone do not help who comes next.** First come, first served, the newcomers wait behind the document, and with small pieces longer than before: 3.85 s at 500, 11.5
  s at 100.
* **The order does.** If each step is shared between who came first and the shortest prompts, 95 of 100 first words come within half a second (at 500), and the document waits
  0.3 s longer. (A third rule, shortest first, does as well for the chats, but lets a long prompt be overtaken for ever.)

This was a surprise. "Read long prompts in pieces" is the usual advice, and it is only half of it.

How large should a piece be? Everyday chats at one server, once with time to spare, and once with more than it can take. Whoever sees no word after 2 s leaves:

| Requests/s | One step reads | Useful | Useful if 120 ms a word are promised | Left without a word | Words too slow | Between two words p95 |
|---|---|---|---|---|---|---|
| 1.4 | everything | 97.55% | 99.3% | 0.35% | 1.95% | 142 ms |
| 1.4 | 500 tokens | 97.55% | 98.8% | 1.2% | 1.2% | 143 ms |
| 1.4 | what fits into 100 ms | 97.2% | 97.2% | 2.8% | 0% | 99 ms |
| 2.2 | everything | 42.65% | 73.75% | 19.75% | 37% | 318.5 ms |
| 2.2 | 500 tokens | 44.7% | 80.05% | 18% | 37.5% | 167 ms |
| 2.2 | what fits into 100 ms | 80.8% | 80.8% | 19.2% | 0% | 100 ms |

At 1.4 a second the three are the same. At 2.2 a fixed piece of 500 is hardly better than none: 500 tokens are 100 ms on top of the words, so whenever somebody reads,
everybody is slower than promised. A step that reads **what fits into 100 ms** nearly doubles the useful answers.

But look at the next column. If 120 ms are promised, all three are within ten points of each other. So the advice is not "100 ms". It is: **make the step limit the same as
your promise.**

**What this does not show:** that a useful answer never stands still. The promise is an average over the answer. With everything read at once, 211 of 792 chats of the first
crowd stood still for a second or more, and 184 of these were useful all the same, one with a pause of 4.4 seconds. If that matters to you, promise the longest pause as well.

### 5. The memory is full (`memory_full.json`)

One server and short prompts with long stories, about 1,170 words on average. They come in small, and grow. People leave if nothing has come after 2 s:

| When the memory is full | Useful at 0.6/s | Useful at 0.8/s | Useful at 1.2/s | Left without a word at 1.2/s | Answered, but too slow between words at 1.2/s | Memory in use at 0.8/s | Put back at 1.2/s | Tokens read again for 100 words at 1.2/s | Words/s at 1.2/s |
|---|---|---|---|---|---|---|---|---|---|
| refuse what may not fit | 77.7% | 58.8% | 40.3% | 59.7% | 0% | 35.8% | 0 | 0 | 555.5 |
| wait until the largest answer fits | 78.5% | 60.1% | 40.5% | 59.5% | 0% | 36.2% | 0 | 0 | 558.8 |
| put back, keep 0% free | 97.1% | 67.4% | 19.2% | 48% | 29.7% | 87.3% | 1,628 | 32.1 | 712.6 |
| put back, keep 5% free | 96.8% | 76.1% | 44% | 47.6% | 7.5% | 83.3% | 192 | 8.1 | 729.6 |
| put back, keep 10% free | 96.1% | 76.7% | 48.7% | 46.8% | 3.9% | 78.9% | 83.5 | 4.1 | 727.5 |
| put back, keep 20% free | 94.7% | 75.2% | 50.5% | 48.2% | 0.5% | 69.4% | 12 | 0.8 | 711.4 |
| put back, keep 40% free | 87.4% | 70.2% | 47.9% | 51.8% | 0% | 54.6% | 0 | 0 | 663.5 |

* **Room for the largest answer first** (refuse, or wait) is safe, and wastes the machine: at 0.8 a second only 36% of the memory is in use, and two people in five leave
  although nothing is full. The two are nearly the same here, because whoever waits is gone after 2 s anyway.
* **Put somebody back when it is really full** uses twice as much of it.
* **With nothing kept free it goes round in circles** in a rush. 1,628 times somebody is put back. What is lost is not work: the server writes as many words as with 20% kept
  free. What is lost is the pace: three of ten people get an answer that comes too slowly.
* **How much to keep free?** In a rush 10, 20 and 40% do about equally well. With time to spare, 40% costs nine points. So a little is enough.

**What this does not show:** that 10% is right for you. The share depends on how much answers grow, and on how many end in the meantime. Watch `put_back_total` and
`read_again_tokens_total`.

### 6. Which server? (`choosing.json`, `old_reports.json`, `new_server.json`)

A router and four servers. The conversations belong to 100 companies. Each company has 2,000 tokens of instructions in front of every question, and six of ten questions go on
with an earlier conversation. The question itself has 300 tokens on average, and a prompt with everything before it about 3,100. All rules have the same bounds, also the
simple ones. Only the rows "no bound" do without the four unread prompts, and keep the one long prompt:

| Requests | Rule (under each one: at most 4 unread prompts at a server, 1 of them long) | Useful (lowest to highest seed) | First word p50 | p95 | p99 | Words/s | Cached | Busiest server / average |
|---|---|---|---|---|---|---|---|---|
| conversations, 4/s | in turn | 64.8% (63.3 to 66.8) | 1.27 s | 5.46 s | 7.57 s | 1,002 | 32% | 1.03 |
| conversations, 4/s | shortest queue | 67.85% (64.1 to 69.6) | 1.25 s | 5.28 s | 7.62 s | 1,001 | 31.9% | 1.02 |
| conversations, 4/s | score | 97.25% (96.2 to 97.3) | 0.51 s | 1.71 s | 2.47 s | 1,010 | 49.35% | 1.11 |
| conversations, 4/s | only the beginning, no bound | 92.2% (91.7 to 93.6) | 0.55 s | 2.31 s | 3.61 s | 1,009 | 49.3% | 1.11 |
| conversations, 4/s | only the beginning, with the bound | 93.4% (92.0 to 94.7) | 0.55 s | 2.19 s | 3.2 s | 1,010 | 48.7% | 1.03 |
| conversations, 4.5/s | in turn | 21.55% (15.0 to 29.1) | 3.7 s | 8.1 s | 10.32 s | 1,032 | 29.35% | 1.02 |
| conversations, 4.5/s | shortest queue | 20.9% (14.9 to 28.5) | 3.73 s | 8.06 s | 10.14 s | 1,039 | 29.95% | 1.02 |
| conversations, 4.5/s | score | 89.9% (76.4 to 93.1) | 0.64 s | 3.24 s | 6.06 s | 1,120 | 48.2% | 1.05 |
| single questions, 6/s | in turn | 97.55% (95.7 to 98.5) | 0.34 s | 1.44 s | 2.69 s | 1,460 | 0% | 1.02 |
| single questions, 6/s | shortest queue | 97.35% (95.2 to 98.0) | 0.39 s | 1.53 s | 2.85 s | 1,461 | 0% | 1.02 |
| single questions, 6/s | score | 99.35% (98.7 to 99.5) | 0.32 s | 1.07 s | 1.73 s | 1,461 | 0% | 1.02 |

* **For conversations the score wins.** At 4 a second it keeps 97% of the promises, and the two simple rules 65 and 68%. It finds half of all prompt tokens in the memory, and
  they a third.
* **Most of that is the cache.** Following only the beginning gives 92 to 93%. The queue and the memory add the rest.
* **For single questions there is nothing to find**, and the score is worth two points.
* **In turn or shortest queue?** They differ by less than their own crowds do. This table does not say which one is better.
* At 4.5 a second everybody breaks promises, and with the score the worst crowd is down to 76%. The score moves the edge. It does not remove it.

The router above always knew how every server was doing. Over a network it knows what a server said some time ago:

| 4 conversations/s: reports are | Counts what it has sent since | No bound: useful | first word p95 | Bound of 4: useful | first word p95 |
|---|---|---|---|---|---|
| always now |  | 97.2% | 1.71 s | 97.25% | 1.71 s |
| 1 s | no | 91% | 2.46 s | 92.35% | 2.32 s |
| 1 s | yes | 96.7% | 1.79 s | 96.8% | 1.75 s |
| 5 s | no | 76.45% | 5 s | 80.9% | 3.55 s |
| 5 s | yes | 95.15% | 1.99 s | 95.35% | 1.96 s |

Reports that are five seconds old cost a fifth of the promises, **unless the router adds what it has sent itself since then.** With that they cost two points. The bound helps
as well: 80.9% instead of 76.45 without the correction. With several routers each one knows only what it has sent itself, so we would expect something between the two lines.
That was not measured.

What happens to a server that has just been added? It knows nobody. Three servers, 15 companies, no conversations, and after 200 seconds a fourth one comes:

| Requests/s | Rule | Share of the new server | Useful (lowest to highest seed) | First word p95 |
|---|---|---|---|---|
| 4.5 | shortest queue | 24.6% | 99.85% (99.6 to 100.0) | 0.6 s |
| 4.5 | score | 0% | 99.95% (99.9 to 100.0) | 0.35 s |
| 4.5 | only the beginning, no bound | 0% | 99.9% (48.9 to 100.0) | 0.39 s |
| 4.5 | only the beginning, with the bound | 0.25% | 100% (99.9 to 100.0) | 0.35 s |
| 7 | shortest queue | 25.55% | 99.35% (99.2 to 99.6) | 0.8 s |
| 7 | score | 29.2% | 99.75% (99.5 to 99.8) | 0.46 s |
| 7 | only the beginning, no bound | 3.5% | 62.5% (24.2 to 65.4) | 52.52 s |
| 7 | only the beginning, with the bound | 24.25% | 99.55% (99.3 to 99.8) | 0.47 s |

At 7 a second the three are too few. Whoever follows only the beginning sends everybody to the old ones, because the new one never has anything: 3.5% of the requests go there,
and the p95 of the first word is 52 s. The bound of four repairs that, and so does the score, which has the bound too. (Without the bound the score still finds the new server,
but in one of four crowds only 91% were useful: a run of its own.) At 4.5 a second the new server gets nothing, and nobody is hurt by it, except in one of four crowds without
the bound (48.9%).

**What this does not show:** that the score is worth 30 points in your system. That is one load, with 2,000 common tokens. And it does not show hundreds of servers. The
largest fleet at a steady load on this page has eight servers.

### 7. When to order a server (`signals.json`)

Three servers and one hour. A new server needs 240 seconds. In the first hour more people come, from 1.5 to 6 a second. In the second one the number of people stays at 3 a
second, and their answers get longer, from 125 to 700 words on average. In the third nothing happens: 1.2 a second. "Too late" begins with the first minute in which fewer than
95% of the answers are useful, if four more such minutes follow. The minute and the seconds in a cell are two medians of four crowds, so they do not always fit together. When
does each signal reach its limit?

| Signal and limit, for one server | more people (too late in minute 47) | longer answers (too late in minute 41) | a quiet hour |
|---|---|---|---|
| GPU busy, 90% | minute 0, 2,775 s before | minute 0, 2,430 s before | minute 1 |
| requests a second, 1.4 | minute 30, 1,035 s before | never | never |
| waiting for a first word, 2 | minute 49, 60 s **after** | minute 38, 75 s **after** | never |
| waiting for a first word, 0.5 | minute 7, 2,025 s before | minute 3, 1,995 s before | never |
| memory in use, 80% | minute 48, 60 s **after** | minute 34, 195 s before | never |
| memory in use, 37% | minute 28, 900 s before | minute 23, 1,065 s before | never |
| first word p95 of one minute, 1 s | minute 7, 1,560 s before | minute 4, 1,695 s before | minute 8 |
| first word p95 of five minutes, 1 s | minute 37, 720 s before | minute 26, 870 s before | never |
| requests inside, 18 | minute 31, 825 s before | minute 23, 1,065 s before | never |

* **The GPU is busy in every hour, the quiet one too.** One request is enough to keep it running. No limit can repair this signal.
* **The number of requests does not see longer answers.** It never fires in the second hour.
* **For all others the limit decides, and not the name.** "Memory at 80%" comes a minute too late in the first hour, and in the second one three minutes early, which is less
  than a server needs. "Memory at 37%" comes a quarter of an hour early. A queue of 2 comes after the damage, and a queue of 0.5 half an hour before it.
* **A percentile over one minute is nervous.** It fires in minute 8 of the quiet hour. Over five minutes it does not.

Now an autoscaler listens to each of them, and keeps nothing in reserve. Useful answers, server hours and orders (**two crowds only**):

| An autoscaler that wants for each server | more people: useful | server hours | ordered | longer answers: useful | server hours | ordered | a quiet hour: useful | server hours | ordered |
|---|---|---|---|---|---|---|---|---|---|
| GPU busy, 90% | 99.8% | 7.3 | 5 | 99.8% | 7.3 | 5 | 100% | 7.2 | 5 |
| requests a second, 1.4 | 99.7% | 3.7 | 4.5 | 80% | 3.2 | 2 | 100% | 2.1 | 0 |
| waiting for a first word, 2 | 87.8% | 4.9 | 18.5 | 81.7% | 5.4 | 22 | 100% | 2.1 | 0 |
| waiting for a first word, 0.5 | 99.8% | 6.3 | 11 | 99.7% | 6 | 16 | 100% | 3.7 | 9.5 |
| memory in use, 80% | 89% | 3 | 5 | 92.3% | 3.3 | 5 | 100% | 2.1 | 0 |
| memory in use, 37% | 99.5% | 4 | 9 | 99.5% | 4.8 | 10 | 100% | 2.1 | 0 |
| first word p95 of one minute, 1 s | 99.8% | 4.3 | 3 | 99.8% | 4.8 | 4.5 | 100% | 3.5 | 2 |
| first word p95 of five minutes, 1 s | 99.7% | 3.7 | 4 | 99.7% | 4.1 | 3.5 | 100% | 2.5 | 0 |
| requests inside, 18 | 99% | 4.3 | 11 | 99.5% | 4.5 | 9.5 | 100% | 2.1 | 0 |

Listening to "busy" gives good answers for 7.2 server hours in the quiet hour, where 2.1 are enough: it orders everything it may. The late limits (80% of the memory, a queue
of 2) lose between 8 and 18 answers of 100. Four others are close together: requests inside, memory at 37%, and the first word over five or one minute.

**How to find your limit.** Load one server until it just keeps its promise. Read what each gauge says at that moment, and take that. Here it is 18 requests inside, which are
37% of the memory. This lesson uses the requests inside, because they rise before anybody waits. The first word rises when people wait already.

**What this does not show:** that memory at 80% is a bad alarm everywhere. It is late here because a server that does well has a memory that is one third full. With long
prompts and few people it may be the other way round.

### 8. How many in reserve? (`spares.json`)

In ten minutes the load grows from 2 to 8 chats a second, 0.6 more every minute. One server is counted as 1.42 chats a second, which is 80% of what the formulas give it. While
a new one starts, `0.6 / 60 x 240 = 2.4` more chats a second arrive. That is the work of 1.7 servers, so two have to stand ready, and three if one may die in the same ten
minutes:

| Servers in reserve | Promises broken (formula: 2) | One server dies as well (formula: 3) | Cost of the reserve a day |
|---|---|---|---|
| 0 | 13.6% | 21.7% | $0 |
| 1 | 2.9% | 14.5% | $96 |
| 2 | 0.2% | 6.2% | $192 |
| 3 | 0.1% | 0.2% | $288 |

The formula is right in both columns: with one server less the broken promises jump. The third one costs $96 a day, and is worth next to nothing until the day on which a
server dies.

**Batch jobs can be a part of the reserve.** Six servers have time to spare and work on jobs. Then for five minutes more than twice as many people come:

| Beside the chats run | Chats useful before the crowd | Chats useful in the crowd | Tokens of jobs a minute | Put back |
|---|---|---|---|---|
| no batch jobs | 100% | 99.9% | 0 | 0 |
| batch jobs, first come, first served | 99.5% | 5.9% | 475,913 | 0 |
| batch jobs, a line that is fair between customers | 99.5% | 61.8% | 412,625 | 0 |
| batch jobs, chat first in line | 99.3% | 78.7% | 410,125 | 0 |
| batch jobs that give way | 99.3% | 91.1% | 385,854 | 522.5 |

* First come, first served, the jobs that were there first keep the servers. 5.9% of the chats in the crowd are useful.
* Putting chats first *in the line* is not enough. The jobs are in the batches already, and sit in the memory.
* If jobs **give way**, 91% of the chats are useful. The price is 19% fewer job tokens than first come, first served, and 6% fewer than with chats first in line. About 520
  times a job is put back and read again.

**And how does a server leave?** The people go home within a quarter of an hour, and here a server goes after one calm minute and not after five. About seven are retired. Four
or five of them were running. The others are orders that were taken back while the server was still starting:

| Servers that are not needed | Retired | Answers cut | Answers that moved | Longest pause of a moved one |
|---|---|---|---|---|
| cut the answers off | 7 | 24.5 | 0 | 0 s |
| send them on to other servers | 7.5 | 0 | 22 | 2 s |
| let them finish | 7 | 0 | 0 | 0 s |

Finishing first cuts nothing and moves nothing. The minutes in which the leaving servers still run hardly show on the bill: all three ways took 1.3 server hours.

**What this does not show:** a server that does not come. Here every order succeeds. In a real cloud the kind of machine you want may be sold out.

### 9. A server dies in the middle of its answers (`server_dies.json`)

First one answer of 60 words. Its server dies after 25. The other server reads the prompt and the 25 words, 34 tokens, and goes on. All 60 words are the ones that would have
been, and the pause is 28 ms instead of 21. That is what it costs if somebody else has time.

Then four servers with people in front of them. One dies at second 200, and a new one is there 240 seconds later. **Eight crowds** this time, because one bad moment decides
much:

| Chats/s | The answers that broke off | Answers | Cut | Pause p50 | Longest pause | Longest pause of others | First word p95, next minute | Useful, next minute | Useful until the new server is up (lowest to highest seed) | From the smaller model |
|---|---|---|---|---|---|---|---|---|---|---|
| 4 | the answers end | 8 | 8 | 0 s | 0 s | 0.1 s | 0.95 s | 100% | 99.7% (98.7 to 99.8) | 0% |
| 4 | go on elsewhere, each prompt read at once | 7.5 | 0 | 0.67 s | 1 s | 1.33 s | 0.66 s | 100% | 99.9% (99.7 to 100.0) | 0% |
| 4 | go on elsewhere, read in steps of 100 ms | 8 | 0 | 0.56 s | 1.18 s | 0.1 s | 0.97 s | 99.8% | 99.7% (98.7 to 99.7) | 0% |
| 4 | in steps of 100 ms, one of them at a time per server | 8 | 0 | 0.81 s | 1.59 s | 0.1 s | 0.98 s | 99.8% | 99.6% (98.9 to 99.7) | 0% |
| 4 | in steps of 100 ms, and the smaller model after 1 s | 8 | 0 | 0.56 s | 1.18 s | 0.1 s | 0.97 s | 99.8% | 99.7% (98.7 to 99.7) | 0% |
| 6 | the answers end | 22.5 | 22.5 | 0 s | 0 s | 0.1 s | 4.82 s | 76.85% | 45.45% (32.2 to 70.5) | 0% |
| 6 | go on elsewhere, each prompt read at once | 19.5 | 0 | 1.42 s | 2.41 s | 1.77 s | 3.92 s | 46.45% | 33.15% (20.4 to 50.5) | 0% |
| 6 | go on elsewhere, read in steps of 100 ms | 22.5 | 0 | 1.9 s | 4.88 s | 0.1 s | 5.46 s | 57.7% | 42.65% (30.0 to 61.3) | 0% |
| 6 | in steps of 100 ms, one of them at a time per server | 22.5 | 0 | 3.44 s | 7.8 s | 0.1 s | 5.05 s | 62.5% | 43.3% (31.2 to 62.6) | 0% |
| 6 | in steps of 100 ms, and the smaller model after 1 s | 22.5 | 0 | 1.9 s | 4.73 s | 0.1 s | 4.21 s | 78.05% | 68.3% (61.9 to 78.6) | 11.7% |

* **At 4 a second three servers are enough.** Eight answers move and stand still for about half a second. Everybody else hardly notices, as long as prompts are read in steps
  of 100 ms. If prompts are read at once, the longest pause of the others is 1.33 s in the usual crowd (1.76 s in the worst of eight, a run of its own). That is not the fault of the moved prompts: any long prompt does it, and in a run of our own
  without a death it was the same.
* **At 6 a second three servers are not enough**, whatever is done with the lost answers. In the first four ways between 20.4 and 70.5% of the answers are useful until the new
  server is there, and that depends more on the crowd than on the way. But every way meets the same eight crowds, so they can be compared one by one: reading each prompt at
  once is the worst in all eight.
* **The smaller model helps**, because it adds capacity. It takes 12% of the answers, and 68% are useful instead of 43%.
* **Letting the lost answers simply end** looks better for those who come *later*: 77% and not 58% in the first minute, and in each of the eight crowds. Until the new server
  is there little of that is left, 45% and not 43%. Moving 22 answers is extra work for servers that are full. But 22 people were cut off in the middle of a sentence, and they
  are not in that number.
* Reading only one moved answer at a time at each server was meant to spread the rush. It makes the pauses longer, and gains less than a point until the new server is there.
  The switch is off.

**What this does not show:** how long it takes to notice. In the simulation every lost answer comes back in the same instant. A real router waits for a broken connection, or
for a timeout. A server that hangs and keeps its connections open is the worst case. In this lesson it is taken out after two reports in a row that did not come within 2 s,
unless a word has come from it in between. And whether the answers of a smaller model are good enough, nobody can read from this table: it counts promises.

### 10. A flood of long prompts (`flood.json`)

Three servers and 2.5 chats a second. Then one customer sends whole books, three a second for four minutes. Each has 15,000 tokens. That is nine seconds of reading in every
second. What do the others see?

| Protection | Others: useful | Others: first word p50, of those who got one | p95 | Others: not answered | Books answered | Tokens a minute for the flood |
|---|---|---|---|---|---|---|
| nothing | 0.95% | 5.51 s | 9.32 s | 3.95% | 12.65% | 336,261 |
| 120 requests a minute | 0.95% | 5.49 s | 9.46 s | 4.1% | 12.5% | 332,731 |
| 200,000 tokens a minute | 74.25% | 0.48 s | 6.14 s | 0.2% | 9.35% | 245,647 |
| a line that is fair between customers | 76.9% | 0.8 s | 5.3 s | 0.75% | 11.35% | 314,968 |
| both | 92% | 0.42 s | 2.56 s | 0% | 9.35% | 245,644 |
| the flood is batch work, first come, first served | 0.95% | 0.43 s | 3.6 s | 98.85% | 23.2% | 633,830 |
| the flood is batch work, chat first | 89.8% | 0.56 s | 2.56 s | 1.95% | 11.05% | 297,675 |

* **A limit in requests does nothing**: 120 a minute are enough books to fill the servers.
* **A limit in tokens** and **a line that is fair between customers** each save three quarters. Together they save 92%. Look at it minute by minute (a run of its own, not in
  the golden files) and you see why. With the limit alone the first half minute is lost, 7%, and the second one nearly, 22%: a full bucket holds the tokens of a whole minute,
  and the flood may spend them at once. After a minute and a half 95% and more are useful. With the line alone it is the other way round: between 73 and 88% all the time, and
  never well.
* If the flood is batch work, putting chats first saves 90%.

**What this does not show:** many customers who flood together, or one person with a thousand accounts. A line that is fair between names does not help against a thousand
names. See [security](#security).

### 11. Capacity on paper (`capacity_on_paper.json`)

How good are the formulas? One server at 1.2 requests a second, with three kinds of requests that have the same averages:

| Lengths | Prompt | Answer | Step: formula / measured | Writing: formula / measured | Writing and reading, measured | Tokens for one place: from averages | From the formula / measured | Requests/s: by words | By memory |
|---|---|---|---|---|---|---|---|---|---|
| all alike | 1000 | 250 | 43.5 / 42.1 ms | 13 / 13.5 | 14.0 | 1,125 | 1,125 / 1,120 | 1.78 | 1.84 |
| usual | 1001 | 251 | 43.6 / 42.0 ms | 13.1 / 13.6 | 14.2 | 1,126 | 1,232 / 1,252 | 1.77 | 1.81 |
| long tail | 1002 | 250 | 43.5 / 41.9 ms | 13.1 / 13.8 | 14.4 | 1,127 | 1,390 / 1,513 | 1.78 | 1.77 |

* Step and number of answers are right within 5 and 10%. The measured steps are a little shorter, partly because these four crowds have 1.18 requests a second and not 1.2.
* **Averages hide the memory.** With a long tail, one place holds 1,513 tokens. The average prompt and half of an average answer say 1,127. A plan from averages runs out of
  memory with a quarter fewer people than it thinks. The formula with the squares gets most of it.
* For usual lengths one server can take **1.77 chats a second** on paper. That is the lowest of the three limits, with a tenth of the memory left free.

And now with people who come at random. How much of that can be used?

| Servers | at 60% of the formula | at 70% of the formula | at 80% of the formula | at 85% of the formula | at 90% of the formula | at 95% of the formula | Holds up to |
|---|---|---|---|---|---|---|---|
| 1 | 99.3% (97.9) | 98.8% (97.7) | 94.8% (92.2) | 90% (87.0) | 83.4% (79.5) | 77% (76.1) | 70% |
| 2 | 99.7% (99.4) | 99.6% (98.9) | 98.8% (98.0) | 98% (96.3) | 94.4% (91.9) | 87.2% (83.2) | 85% |
| 4 | 99.8% (99.7) | 99.7% (99.6) | 99.5% (99.1) | 99.3% (96.9) | 98.8% (89.5) | 97.2% (83.6) | 85% |
| 8 | 99.8% (99.7) | 99.8% (99.6) | 99.5% (99.3) | 99.3% (99.1) | 99% (98.4) | 97.8% (81.1) | 90% |

In brackets is the worst of four crowds, and "holds" means that even this one has 95% useful answers. **A server alone can be filled to 70%, and eight of them to 90%.** Chance
is what costs: a wave that is too much for one server is spread over eight. From this follows the plan:

| Load | Chats/s at the peak | Tokens/s | Servers, each filled to 90% (measured with up to 8) | In reserve: 1% broken, and 6.7% more chats than planned | Reserve, share | A month, if all run all the time | Or in three equal zones, of which one may go |
|---|---|---|---|---|---|---|---|
| 1x | 10 | 12,513 | 7 | 2 (1 broken, 1 for growth) | 22.2% | $26,280 | 12 |
| 10x | 100 | 125,128 | 63 | 6 (1 broken, 5 for growth) | 8.7% | $201,480 | 96 |
| 100x | 1,000 | 1,251,279 | 628 | 49 (7 broken, 42 for growth) | 7.2% | $1,976,840 | 942 |

The reserve is one server in a hundred that may be broken (at least one), and what the load grows by in the four minutes that a new one needs, if it doubles within an hour.
Large fleets need less of it, 7% and not 22%. The last column is for people who want to survive the loss of a whole zone: two zones have to be enough for the peak, so a third
one of the same size is added. Nothing for growth or for broken servers is in it.

**What this does not show:** the first word. The formulas see averages, and say nothing about it. And 63 or 628 servers have never been measured here. That a fleet of eight
can be filled to 90% does not prove it for hundreds behind one router.

## Usage

The shortest program: two servers, one answer, and a death in the middle of it. This is [sample.py](serving/sample.py):

```python
from serving.prompts import Text
from serving.settings import USUAL, but
from serving.system import System
from serving.work import Work


class Reader:
    """A customer who reads word by word."""

    def __init__(self):
        self.said, self.end = [], None

    def words(self, number, words):
        """One word more."""
        self.said += words

    def ended(self, end):
        """The end of the answer."""
        self.end = end


def main():
    """Ask, kill the server that answers, and read on."""
    system = System(but(USUAL, servers=2))
    question = "tell me about the sea and write 60 words".split()
    reader = Reader()
    system.gateway.open("mia", Work("", "mia", Text("mia", question), largest=100), reader)
    system.loop.run_until(0.5)
    before = len(reader.said)
    [busy] = [server.name for server in system.fleet.servers() if server.batch]
    system.fleet.kill(busy)
    system.loop.run_until(10)

    undisturbed = Text("mia", question)
    assert reader.said == [undisturbed.write() for _ in range(60)]  # nothing twice, nothing missing
    assert reader.end.moves == 1 and reader.end.server != busy
    print(f"{before} words from {busy}, the other {60 - before} from {reader.end.server}")


main()
```

It prints `23 words from large-1-1, the other 37 from large-1-2`. And a plan on paper, for your own numbers:

```python
from serving.formulas import Mix, capacity, servers, spare
from serving.settings import LARGE, but

# Every request as (prompt tokens, of these cached, words of the answer). Take them from your own log.
one = capacity(LARGE, Mix.of([(400, 0, 100), (1_000, 600, 250), (6_000, 2_000, 700)]), promise=0.100, most=48, memory_share=0.9).rate
assert round(one, 2) == 0.79
assert servers(8.0, one, target=0.85) == 12  # eight chats a second at the peak, each server filled to 85%
# In reserve: a load that grows by one chat a second every minute, and one server that may die.
assert spare(1 / 60, LARGE.start, 0.85 * one, losses=1) == 7
assert spare(1 / 60, but(LARGE, weights=50.0).start, 0.85 * one, losses=1) == 5  # if the weights come three times as fast
```

## Real-world examples

Only pages that were opened while this was written, in December 2026. Every gain in a paper belongs to its model, its machine and the system it was compared with. None of them
is a promise for yours.

**How one server works**

* **The running batch** comes from [Orca, OSDI 2022](https://www.usenix.org/conference/osdi22/presentation/yu). It plans every step anew and not every request, so whoever is
  finished leaves at once. The authors report 36.9 times the throughput of the system they compared with, on a model of 175 billion parameters. Our own factor of ten is
  against one request at a time, and has nothing to do with that number.
* **The memory** is the subject of the [vLLM paper, SOSP 2023](https://arxiv.org/abs/2309.06180). For a model of 13 billion parameters [one token takes 800 KB of
  it](https://ar5iv.labs.arxiv.org/html/2309.06180), and in the systems of that time only 20 to 38% of the memory held anything real. Reserving for the longest answer was one
  of three causes: that is "wait until the largest answer fits" in example 5. When the memory is full, the one who came last is put back, as here.
* **Reading in pieces**: [Sarathi-Serve, OSDI 2024](https://www.usenix.org/conference/osdi24/presentation/agrawal). [The paper](https://arxiv.org/html/2403.02310v3) shows a
  server whose answers stood still for several seconds, and has our trade as well: small pieces made the reading up to a quarter longer. It suggests to measure once how large
  a step may be within the promise, and to take that.
* **What a serving program does today**: the [vLLM documentation](https://docs.vllm.ai/en/stable/configuration/optimization) says that long prompts are read in pieces by
  default whenever possible, that words go before reading in every step, and that whoever is put back is read again and not copied out. Its
  [metrics](https://docs.vllm.ai/en/stable/usage/metrics/) have running and waiting requests, memory in use, cached tokens and how often somebody was put back: the same gauges
  as in this lesson.
* **Reading and writing on different servers**, which this lesson does not have: [DistServe, OSDI 2024](https://www.usenix.org/conference/osdi24/presentation/zhong-yinmin). It
  judges a system as we do, by the requests that kept both the first word and the pace.
* **How long real requests are**: [Splitwise](https://arxiv.org/html/2311.18677v2) looked at two services on one day in November 2023, for 20 minutes. The median prompt was
  about 1,500 tokens for programming and 1,020 for conversation. The median answer had 13 and 129 tokens. So your mix may look very different from ours.

**Choosing a server**

* The [Inference Gateway of Google's Kubernetes service](https://docs.cloud.google.com/kubernetes-engine/docs/concepts/about-gke-inference-gateway) scores a server by its
  memory in use, its queue and the cached beginning, the three marks of example 6. It does *not* go on with an answer after an error in the middle: the client gets an error,
  and the stream ends.
* For Kubernetes in general there is the [Gateway API Inference Extension](https://raw.githubusercontent.com/kubernetes-sigs/gateway-api-inference-extension/main/README.md): a
  gateway asks a separate part, the endpoint picker, which server a request should go to. That picker is the router of this lesson. Its development has moved to a project of
  its own, says the page.
* [Preble](https://arxiv.org/html/2407.00023v2) follows the cached beginning only if that saves more reading than is left to do, and sends requests elsewhere when the fullest
  server has too much more than the emptiest. That is another way to write our bound.
* [NVIDIA Dynamo](https://docs.nvidia.com/dynamo/v1.3.0/user-guides/fault-tolerance/request-migration) moves an answer as example 9 does: it keeps every token that was sent,
  and gives prompt and tokens to another worker. It is off by default, and not possible where the answer must follow a grammar.

**Limits**

* [Amazon Bedrock](https://docs.aws.amazon.com/bedrock/latest/userguide/quotas-token-burndown.html) reserves and settles like this lesson: prompt and largest answer are taken
  from the quota at the start, and what was not used comes back at the end. For some models one written token counts as five or ten. In its own example a request with a
  largest answer of 32,000 takes 36,000 at the start and 9,000 in the end.
* [Azure](https://learn.microsoft.com/azure/foundry/openai/how-to/quota) says the opposite: only tokens that were really read or written count, and a higher limit for the
  answer reserves nothing.
* [OpenAI](https://developers.openai.com/api/docs/guides/rate-limits) limits requests and tokens at the same time, tells in headers what is left, and warns that a limit for
  the answer that is too high can cause errors.
* [Fairness in Serving Large Language Models, OSDI 2024](https://www.usenix.org/conference/osdi24/presentation/sheng) says that limits in requests a minute are a crude tool
  that wastes capacity, and gives the next place to the customer who had the least service in tokens. Our fair line is a simple version of it.

**Servers that come late**

* [Google's guide to autoscaling such servers](https://docs.cloud.google.com/kubernetes-engine/docs/best-practices/machine-learning/inference/autoscaling) suggests the queue
  or the size of the batch as the signal. For the queue it says to begin with 3 to 5 and to raise it until the answers get too slow. About the GPU it says that "busy" does not
  measure how much is being done. An [older test by Google](https://cloud.google.com/blog/products/containers-kubernetes/tuning-the-gke-hpa-to-run-inference-on-gpus) saw such
  an autoscaler order too many servers.
* [Feedly](https://feedly.com/engineering/posts/fast-autoscaling-on-gpus) measured 15 minutes and 21 seconds until a new server gave its first answer. About ten of them went
  into an image of more than 20 GB. After their work it was 5 minutes and 50 seconds.
* [ServerlessLLM](https://arxiv.org/html/2401.14351v2) counts at least 26 seconds to fetch 130 GB of weights over a network with 5 GB a second. When it moves an answer, it
  sends the tokens (kilobytes) and not the memory (gigabytes), and reads them again.

**When it goes wrong**

* **OpenAI, June 2025**: [a routine update](https://status.openai.com/incidents/01JXCAW3K3JAE0EP56AEZ7CBG3/write-up) restarted a network service on GPU machines, and many of
  them lost their connection. About 25% of the API calls failed at the worst moment. It took until the next afternoon to bring all servers back. Servers can go all at once,
  and they come back slowly.
* **OpenAI, March 2026**: [a safety switch](https://status.openai.com/incidents/01KJXQDJ6P1CG5YNXKZRY2H6RX/write-up) had paused the program that plans capacity. Its orders
  piled up, made from an old view. When the switch opened, they ran together and took several servers out at once. That is why our autoscaler only looks at first when it is
  switched on again (`test_bug_the_autoscaler_came_back_with_the_news_of_yesterday`).
* [A study of 156 serious incidents](https://arxiv.org/abs/2511.07424) at one provider: about 60% were failures of the program that serves the model, and about 40% of those
  were timeouts.
* [Databricks](https://www.databricks.com/blog/reliable-llm-inference-scale) found that counting waiting requests says little about load, and counts "model units" instead: an
  estimate of the work, from tokens in and out. Router and autoscaler both use it. Servers that hang without an error are found with a small real question when nothing has
  finished lately.
* **Shared caches and privacy**: [an audit in 2025](https://arxiv.org/abs/2502.07776) found by timing alone that seven providers shared cached prompts between customers.
  [vLLM](https://docs.vllm.ai/design/prefix_caching.html) has a salt that keeps customers apart, which the caller has to send. In 2026 [one path forgot to pass it
  on](https://advisories.gitlab.com/pypi/vllm/CVE-2026-105752/). Test the separation on every path.

## Trade-offs

| Choice | You get | You pay |
|---|---|---|
| a limit in requests | the simplest limiter | nothing is protected: 0% useful for the others in example 2, 0.95% in the flood |
| tokens, reserved | 95% useful for the others | customers must say how long an answer may be. A reserve of 80% of the limit halves what they can use |
| tokens, counted afterwards | nobody has to guess | overdrawn by three quarters of a minute; 22 to 29% useful for the others |
| a larger batch | more words a second: 160 at 4, 655 at 80 | the pace: 25 ms a word at 4, 109 at 80. Useful words fall from 614 at 56 to 31 at 80 |
| long prompts in pieces of 500 | nobody stands still for half a second | the long prompt waits 5.6 s and not 4.1 |
| steps of 100 ms, shared | 81% useful in a rush and not 43 | with time to spare 2.8% get no word in time, and not 0.4 |
| keep 10% of the memory free | 49% useful in a rush and not 19 | one point when there is time to spare |
| put back, and read again | twice the memory in use | up to 32 tokens read again for 100 words, if nothing is kept free |
| the score | 97% and not 68 for conversations | a report from every server, and the names of all its blocks |
| follow only the beginning | most of it, 92% and not 97 | a new server gets 3.5% of the requests, if there is no bound |
| one more server in reserve | with a death 0.2% broken promises and not 6.2 | $96 a day |
| jobs that give way | 91% useful in a crowd and not 6 | 19% fewer job tokens |
| let servers finish | no answer cut or moved | up to ten minutes of rent for each |
| move an answer | nobody is cut off | half of the pauses are above 0.6 s if there is room, and above 1.9 s if not (the longest in a usual crowd: 4.9 s), and full servers have more to read |
| the smaller model as a fallback | 68% useful and not 43 while a server is missing | answers that may be worse, and a server that stood idle nearly all of the simulated day |

## Back-of-the-envelope

* **One chat** of 1,000 tokens and 250 words is `1,000 x 0.2 + 250 x 1 = 450 ms` of work. The fixed part of the steps comes on top.
* **By words**: a step of 100 ms has 80 ms for work. `0.8 / 0.45 = 1.78` chats a second.
* **By memory**: with 1,232 tokens for each place, 60,000 hold 48.7 answers. A step for so many, with the reading for newcomers in it, takes `20 + 48.7 x 450 / 250 = 108 ms`,
  an answer 27 s, and `48.7 / 27 = 1.8` chats a second come and go.
* **A book** of 15,000 tokens is `15,000 x 0.2 = 3 s` of reading. Three a second are nine seconds of work in every second: more than eleven servers, if a step may last 100 ms,
  and nothing is written yet.
* **A server that starts** in 240 s, while the load grows by 0.6 a second every minute: `2.4 / 1.42 = 1.7`, so two in reserve.
* **Copying weights** of 40 GB at 2.5 Gbit a second takes at least `40 x 8 / 2.5 = 128 s`, and at 50 Gbit 6.4 s. The network of the machine decides, long before the store
  does.
* **One step of 100 ms for 48 people** writes 480 words a second. The same server alone with one of them writes 48.

### When not to run your own servers

A server costs the same whether anybody asks or not. The lesson's `large-1` costs $4 an hour, and alone it can be filled to 70% of 1.77 chats a second. That is 5.58 million
tokens an hour, so **at best** a million tokens cost `4 / 5.58 = $0.72`. That holds only if this load is there day and night.

| Your fleet | Used all the time at its peak | Half of it on average | A tenth on average |
|---|---|---|---|
| 1 server, nothing in reserve | $0.72 | $1.43 | $7.17 |
| 9 servers for 10 chats/s, 2 of them in reserve | $0.80 | $1.60 | $7.99 |
| 677 servers for 1,000 chats/s, 49 in reserve | $0.60 | $1.20 | $6.01 |

Dollars for a million tokens, prompt and answer together, from the formulas and an invented price, if the number of servers stays the same all day. An autoscaler that follows
the load is somewhere between the columns. Compare your row with what a provider asks for a model that is good enough for you. **Most who are in the last column should pay by
the token**, and so should everybody who cannot name the person who gets up at night. Own servers pay off with a steady load, or when prompts may not leave your network, or
when the model is your own.

## Failure modes

| What goes wrong | What happens here | Test |
|---|---|---|
| a server dies in the middle of its answers | they go on elsewhere, each word once and in order | `test_a_server_dies_in_the_middle_of_its_answers` |
| no other server is there | the answer ends with `interrupted` and the number of words, or with `busy` if there was no word yet | `test_an_answer_that_nobody_can_finish_ends_with_a_word_about_it` |
| a request kills every server that it meets | it may move twice, and then it ends | `test_a_request_that_kills_servers_gets_no_third_one_to_kill` |
| a server accepts and never says a word | after two reports without an answer, and no word in between, it is taken out, and its work goes on elsewhere | `test_a_server_that_accepts_and_never_says_a_word_is_a_dead_one` |
| one customer floods the system with long prompts | limit in tokens, fair line, one long prompt at a server | `test_a_flood_of_long_prompts_with_limits_and_a_fair_line` |
| the same without protection | short questions wait more than 20 s | `test_a_flood_of_long_prompts_drowns_everybody_if_nobody_stops_it` |
| the autoscaler is off that day | the servers that are there go on | `test_the_autoscaler_is_down_that_day` |
| the weights come slowly, or not at all | the new server is late, and what is loaded is not lost. The others serve | `test_the_weights_come_slowly_while_a_server_starts` |
| a customer hangs up | the server stops at the next step, and the memory is free | `test_a_customer_hangs_up_in_the_middle_and_the_server_stops_at_the_next_step` |
| the memory is full in the middle of an answer | the last one is put back, and loses no word | `test_the_last_one_who_came_is_put_back_and_loses_no_word` |
| a job is too large to fit just now | chats pass it, for ten minutes at most | `test_chats_pass_a_large_job_for_a_while_and_then_nobody_does` |
| nobody has time | the chat is told `busy` after 5 s in line, and pays nothing | `test_somebody_who_waits_too_long_is_told_that_everybody_is_busy`, `test_the_limit_gets_back_what_was_not_used_whatever_the_end_is` |
| the router is gone | 503 `lost` at once | `test_a_dead_router_is_an_answer_too` |
| the router dies in the middle | the answer ends with `lost`. Nobody else knows the words, so nobody goes on | `test_a_router_that_dies_in_the_middle_ends_the_answers` |
| the store of the usage log is away | answers go on, and up to 10,000 lines wait at the gateway. After that the oldest are lost and counted | `test_the_log_goes_on_without_its_store_and_catches_up` |
| nobody reads the log of the program | up to 10,000 lines wait, more are lost, and the service goes on. Bills come from the usage log | `test_the_log_loses_lines_before_it_waits` |
| the autoscaler was off for a while | it looks once before it orders or retires | `test_switched_on_again_it_looks_before_it_orders` |
| reports are old | the router adds what it has sent since | `test_an_old_report_is_corrected_by_what_was_sent_since` |
| a mistake in the code | the customer gets 500 `internal`, the clock goes on | `test_a_mistake_in_the_code_is_an_answer`, `test_the_real_clock_goes_on_after_an_event_that_fails` |
| a client says nothing, or one byte a second | after ten silent seconds, or 30 for the whole request, the connection is closed | `test_a_client_that_says_nothing_does_not_hold_a_thread_for_ever`, `test_bug_a_client_that_sent_one_byte_a_second_kept_its_thread` |

## Security

* **Who is it?** A login is signed (HMAC-SHA256), names the customer and whether they may ask for chats, and ends after 15 minutes (a day in `make run`). Priority comes from
  the login. `X-Priority` and `X-Customer` are read by nobody. Everybody may ask for less than they are allowed (`"job": true`), and nobody for more.
* **Prompts are private.** They hold contracts, code and letters. So the log of the gateway, the usage log and the metrics hold counts and never a word
  (`test_every_answer_is_one_line_in_the_log_without_the_prompt`, `test_no_line_of_the_log_holds_a_word_of_the_prompt`, `test_no_customer_is_named`). The words themselves are
  only in the memory of the gateway, the router and the model servers, and gone when the process ends.
* **The cache must not tell.** A cached prompt is answered sooner, and whoever measures time could ask "has somebody sent this?". The names of the blocks contain the customer,
  so the same prompt from somebody else is as slow as a new one (`test_the_prompt_of_somebody_else_cannot_be_seen_and_not_be_measured`). `cached_tokens` in the answer tells
  customers only about their own prompts and about published beginnings. **Publish only what may be public.** What a customer writes after a published beginning is private
  again.
* **What a customer can still notice**: how busy the servers are, because words come later; whether a published beginning was used lately; and that an answer has moved, or
  came from the smaller model. The names of requests are random, so they do not tell how many there are.
* **Three keys for three doors**: customers, operators, calls between services. A stolen one opens only its own. They come from `LOGIN_KEY`, `ADMIN_KEY` and `HOP_KEY`, at
  least 32 characters each, or are made at the start. None is in the repository.
* **Calls between services** are signed for one receiver, one method, one path and one body. They are refused after ten seconds, and when they come a second time
  (`test_a_call_that_was_heard_on_the_network_is_worth_nothing`). Only a receiver that has just started again does not remember, so there a call could be repeated for ten
  seconds. Between machines use TLS as well: a signature hides nothing, and these calls carry prompts.
* **A flood is also an attack on the bill.** Every customer has a limit in tokens and in requests that run. Against a thousand invented customers neither helps, nor does the
  fair line. Then the answer is a limit for new accounts, and one for all of them together, in front of this gateway.
* **Sizes have ends**: 600,000 bytes for a request at the two outer doors and twice as much between the services (words that are out already come on top there), 10 s of
  silence, 30 s for the whole request. Two lengths that differ, chunked bodies and broken headers are refused.
* **Operators** have a port, a key and two roles. A viewer changes nothing. Every order is written down *before* it is carried out, and how it ended afterwards. Whoever is
  turned away is in a list of their own. The laboratory (`/admin/lab/...`) breaks things on purpose. It is open in `make run`, the load test and the tests. Do not take it
  along.
* **What the model says** is outside this lesson: harmful answers, prompts that try to change the instructions, and data that should not be in an answer need checks of their
  own, before and after the model.

## Going deeper: running it at scale

![Seven panels. Ways of choosing one of four servers, with old reports and with a new server. Signals for one more server in a growing hour, each with its limit. Servers in reserve against broken promises. Batch jobs in a crowd, and protection against a flood. One of four servers dies. One simulated day for three versions of the system: 24.45%, 78.95% and 99.65% of the chats are useful. A capacity plan for 10, 100 and 1,000 chats a second.](docs/scaling.png)

### 1. Scaling

* **Gateway.** It keeps the buckets of the limits, and nothing else that matters. With several gateways the buckets need a store that all of them share, or each gateway gets a
  part of every limit. Reserve and settle are then two writes for each request.
* **Router.** It keeps the reports, the accounts of the line, and the words of every answer that is running. With several routers each one counts only what it has sent itself,
  and has a line of its own. Let each customer's conversations go to the same router, so that at least one of them knows. This lesson has one router and has not measured
  several.
* **Model servers** share nothing. That is why they are easy to add and expensive to lose: memory, cache and running answers go with them.
* **Reports carry the names of all blocks.** 60,000 tokens are 600 names for each server, every half second. That is nothing for eight servers. For hundreds of them send only
  what has changed, or remember in the router what was sent where.
* **At some size cut the system into parts** ([cells](../cell-based-architecture/)): each with its own router and its own servers, and customers who stay in one part. Then a
  mistake in one router stops a part and not everything.

### 2. Consistency

* **One end for each request.** Whatever happens, the gateway settles once. A repeated settle would give tokens away: `Grant` in [limits.py](serving/limits.py) closes itself.
* **The limit is exact at one gateway, the usage log is late.** Decide with the bucket, bill with the log. A line that could not be written waits, and each one has the id of
  its request, so a second copy can be found.
* **Old reports are wrong, and good enough**, as long as the router corrects them and has a bound.
* **An answer is not a fact.** A model that picks its words at random says something else when it is asked again. After a move the customer reads one sentence from two
  servers. It goes on where it was, but nobody can say what the first server would have said. In this lesson the next word depends only on the words before it, so the tests
  can check every single one.

### 3. Failure handling

* **Every wait has an end**: 5 s in the line for a chat, 30 s for an answer that looks for its next server, 10 minutes for the whole chat, 4 hours for a job in the line, 2 s
  for a report.
* **Silence means trouble.** Who has nothing to say on a stream sends an empty line every 10 s. So 60 s without a byte is a dead peer, and a job may wait for hours all the
  same.
* **Refuse before the work, not after it.** A prompt that can never fit, a limit that is used up, a line in which nobody gets a turn within 5 s: all of these are answered
  before a server has read a token (unless the server that was reading has died).
* **Fail static**: without the autoscaler the fleet stays as it is.

### 4. Observability

`GET /metrics` has 30 metrics. No customer is named in them. These say how the promises are, and why:

| Metric | What to look at |
|---|---|
| `chats_kept_total`, `chats_missed_total` | **the promise.** Missed ones were too late, too slow or not answered. Whoever was refused at the door, or left, is in neither |
| `first_word_seconds` | a histogram. It holds only those who got a word: read it beside `chats_missed_total` |
| `requests_inside{kind}` / `servers{model,state="ready"}` | the signal. Above 18 for each server it is time to order one |
| `line` | requests in front of all servers. More than a few for a minute: no server has a place |
| `answers_total{finish}`, `answers_asked_total`, `answers_inside` | how requests end. `busy`: too few servers. `token_limit`: somebody wants more than is allowed |
| `cached_tokens_total`, `read_tokens_total` | the share that need not be read. If it falls, somebody has changed the top of a prompt, or servers are new |
| `read_again_tokens_total`, `put_back_total`, `moved_total` | work done twice. Put back all the time: the memory is too full |
| `written_words_total`, `steps_total`, `busy_seconds_total` | words for each step is the batch that you really have. Busy says next to nothing |
| `batch{server}`, `memory_held_tokens{server}`, `memory_limit_tokens{server}` | is one server much fuller than the others? |
| `breaker_open{server}`, `servers_gone_total` | which server does not answer. 1 is open, 2 lets one request look |
| `autoscaler_want` against `servers{model,state}` | it wants more than are ready: they are starting, or cannot be had |
| `autoscaler_on`, `autoscaler_seconds_since_look` | nobody looks after the fleet |
| `customer_tokens_total{kind}`, `smaller_total` | what was used, and how often the smaller model had to help |
| `usage_waiting`, `usage_lost_total` | lines of the bill that wait, and lines that are gone |
| `http_requests_total{service,status}` | 500 is a mistake in the code. 499: customers leave before the first word |

**Always look at the first word and the pace together.** A server that lets everybody in has a wonderful first word and a terrible pace, and one that lets nobody in has it the
other way round.

### 5. Load test

`make load-test` has two parts. **The first is a simulated day** with 58,000 chats, batch jobs all day, a server that dies at 10:30, and from 14:00 to 14:20 a customer who
sends books. It is a time-lapse: each of the 24 hours lasts 15 minutes. So the load changes four times as fast as on a real day, which is harder for the autoscaler. Three ways
to build the same thing:

* **as first built**: five servers, in turn, first come, first served, room for the largest answer, prompts read at once, a limit of 600 requests a minute, nobody watches.
  After a death somebody orders a new server five minutes later;
* **as often built**: put back when full, cached beginnings, pieces of 500 tokens, the shortest queue, chats first, and an autoscaler that wants at most two waiting requests
  for each server;
* **all of this**: what this page has built.

| System | Chats: useful (lowest to highest seed) | First word p50 | p95 | p99 | Between two words p50 / p95 / p99 | Useful in the hour after a server died | Useful in the flood |
|---|---|---|---|---|---|---|---|
| as first built | 24.45% (23.2 to 25.3) | 259.71 s | 362.94 s | 517.39 s | 32 / 33 / 679 ms | 0% (0.0 to 0.0) | 0% (0.0 to 0.0) |
| as often built | 78.95% (77.7 to 79.9) | 0.66 s | 49 s | 118.34 s | 25.5 / 137 / 143 ms | 80.7% (70.3 to 84.4) | 2.35% (0.7 to 5.6) |
| all of this | 99.65% (99.0 to 99.7) | 0.28 s | 1.09 s | 1.63 s | 28 / 99 / 99 ms | 99.6% (99.5 to 99.8) | 97.9% (73.6 to 99.5) |

| System | Words/s | Tokens/s | Prompt tokens cached | Server hours of large-1 (6 hours) | And of small-1 | Cost (6 hours) | Chats: useful | Dollars for a million useful words |
|---|---|---|---|---|---|---|---|---|
| as first built | 666 | 8,241 | 0% | 29.9 | 0 | $119.67 | 24.45% (23.2 to 25.3) | $24.81 |
| as often built | 736 | 6,617.5 | 30.95% | 40.4 | 0 | $161.58 | 78.95% (77.7 to 79.9) | $12.72 |
| all of this | 731 | 4,489 | 53.9% | 27.8 | 6 | $117.27 | 99.65% (99.0 to 99.7) | $7.47 |

* **As first built**, the morning is too much for five servers. The line at the servers does not get shorter for hours, because in this version nobody leaves it before the ten
  minutes of the gateway are over: at 9:00 no chat is useful any more, and that lasts for ten of the day's hours. With impatient people it would have more useful answers, and
  many people who left.
* **As often built** loses one answer in five, and costs more than the other two. It orders when people wait already, sends servers home when nobody does, and begins again.
* **All of this** keeps 99.65% of the promises, for the lowest price of the three. It reads less than half as many tokens as "as first built" (3,758 a second and not 7,575,
  without the written words that the table counts too), because 54% are cached.
* **In the flood** it keeps 97.9% in the usual crowd, **and 73.6% in the worst of four**. A flood that meets an unlucky moment still hurts.

What is each part worth? Step by step from the first to the last, with three crowds (the step to "as often built" and the last one change several things at once; with the steps of 100 ms jobs also begin to give way, which hardly shows):

| One change at a time (3 seeds) | Chats: useful | In the flood | Server hours (6 hours) | Cost (6 hours) | Dollars for a million useful words |
|---|---|---|---|---|---|
| as first built | 24.3% (23.2 to 24.6) | 0% (0.0 to 0.0) | 29.9 | $119.67 | $25.02 |
| as first built, and put back instead of wait, cached beginnings | 76.2% (75.5 to 77.2) | 0.6% (0.5 to 1.1) | 29.9 | $119.67 | $9.64 |
| as often built | 78.2% (77.7 to 79.9) | 2.1% (0.7 to 5.6) | 41.2 | $164.69 | $13.08 |
| as often built, and requests inside as the signal, 2 in reserve | 94.9% (94.4 to 95.1) | 1.6% (1.1 to 2.9) | 30.6 | $122.26 | $8.11 |
| that, and the limit in tokens | 97.5% (97.2 to 98.3) | 45.4% (36.7 to 80.4) | 29.3 | $117.18 | $7.58 |
| that, and the score | 99.5% (97.7 to 99.5) | 86.7% (16.3 to 91.5) | 28 | $112.18 | $7.10 |
| that, and steps of 100 ms that short prompts share | 99.5% (97.6 to 99.6) | 91.8% (17.5 to 96.8) | 28 | $112.05 | $7.09 |
| all of this | 99.6% (99.0 to 99.7) | 97.2% (73.6 to 99.5) | 27.8 | $117.28 | $7.47 |

* The largest steps are the memory and the cache (24 to 76%), and then **the right signal with two servers in reserve** (78 to 95%, and a quarter cheaper).
* The limit in tokens, the score and the steps of 100 ms bring the day from 95 to 99.5%, and they decide the flood. But with all three the worst crowd still has only 17.5%
  there.
* The rest (moves, bounds, the fair line, the smaller model) costs 5% more, and that is the server of the smaller model. On an ordinary day it is worth nothing
  that can be seen. In the worst crowd of the flood it is the difference between 18 and 74%.
* The smaller model answered fewer than one chat in a thousand on this day, and its server cost $6. It is an insurance, like the reserve.

**The second part is real**: eight customers at the same time, answers as streams over HTTP, a server that is killed while it writes. The run fails if one of the lines with
`[ok]` is not true. It does not check speed. From one run (the counts differ a little from run to run):

```text
Real HTTP run (gateway, router, model servers and operators on loopback ports, every answer a stream)

requests of 8 customers at the same time   96, and 2 of a ninth one afterwards
answered, hung up, refused                 68, 10, {'token_limit': 18}
answers on the server that was killed      2, moved 2
words read, prompt tokens from the cache   4,569, 6,700
on this machine (not checked)              first word p50 38.1 ms
[ok] every answer is complete: each word once and in order
[ok] and it is the answer to this prompt, also after a server died
[ok] refusals have a documented reason
[ok] nobody used more than the limit, and nothing is reserved any more
[ok] no memory went over its limit, and all of it was given back
[ok] the prompt of somebody else is never in the cache
[ok] one line in the usage log for each request
[ok] the dead server was replaced
```

### 6. Capacity planning: 1x, 10x, 100x

The numbers are in the last table of [example 11](#11-capacity-on-paper-capacity_on_paperjson): 7 + 2 servers for 10 chats a second at the peak, 63 + 6 for 100, and 628 + 49
for 1,000. What changes besides the number:

**1x: nine servers, $26,280 a month.** The reserve is a fifth of the bill. One death is an event. One router and one gateway are enough for the load, and each needs a second
one in case it dies. Do the simple things first: a limit in tokens, a running batch, a reserve. Order servers for the working day by the clock if you know it.

**10x: 69 servers, $201,480.** The reserve is 9%, so a unit costs less. Expect that on most days something is broken or starting. Three zones pay off now: 96 servers in three
equal zones survive the loss of one, against 69 that do not. Buy the base for a year and rent the rest. Expect the score to matter more, because one company's beginning lies
on a smaller part of all servers. Limits need a shared store.

**100x: 677 servers, nearly two million dollars a month.** Nothing on this page was measured at this size. Expect three things to break: one router (its line, its reports and
its streams), the weights store on a morning on which 100 servers start at once, and the supply of machines. Cut the fleet into cells of some dozen servers, test one cell to
its limit, and add cells. One percent better use of the machines is now worth $20,000 a month, so measure your own step times and read about separate servers for reading and
writing.

**Prices are inputs too.** With your numbers, `make examples` prints your table.

### 7. How to choose the limits of a customer

1. **Find out what a server can do**, in seconds of work. A chat of this lesson is 0.45 s. A book of 15,000 tokens with an answer of 200 words is 3.2 s, seven chats. One
   server has 0.8 s of work in every second to give away before a step takes 100 ms.
2. **Decide how much of the fleet one customer may have on a bad day.** In example 10 it is 200,000 tokens a minute. As books that are 13 a minute, or 42 s of work, a bit more
   than a quarter of what three servers can give (144 s). The others need 68 s. Both fit, so the limit can protect them.
3. **The bucket holds one minute.** A customer who was quiet may spend it in one second. That is why the first half minute of the flood is lost when there is only a limit. If
   you have no fair line, use a smaller bucket, or limit what runs as well.
4. **Set the largest answer to a tenth of the limit or less.** Then the reserve costs next to nothing (example 2). At 40% it left 12% of the limit unused, and at 80% half.
5. **A limit on what is running is a net and no fence.** Set it well above what a person needs: 50 here. At 2 it refused nearly half of ordinary questions.
6. **Keep a limit in requests for the door itself.** Thousands of tiny requests cost logins, connections and lines in the log, even if they hardly cost a token.
7. **Say why, and when to come back.** `token_limit` with `Retry-After: 26` is an answer that a program can use. A request that is larger than the whole limit gets no
   `Retry-After`: it can never work.
8. **Look once a month at who is refused.** `answers_total{finish="token_limit"}` says how many, the usage log says who.

This lesson counts a prompt token and a word the same. In its own formula a word costs five times as much, and nine times if the fixed part of a step for 25 people is divided
among them. Example 10 is about readers, so it hides this. If your customers write long answers, let words weigh more in the limit, as [one provider
does](https://docs.aws.amazon.com/bedrock/latest/userguide/quotas-token-burndown.html).

## Running it in production

### Where it would run

![The plan on AWS, not deployed. Customers reach an Application Load Balancer. Gateway, router, small-1 and large-1 tasks run on ECS Managed Instances in private subnets of three zones, and Capacity Reservations hold machines for large-1. Endpoints lead to CloudWatch, Cloud Map, DynamoDB, Secrets Manager, ECR, S3 for the weights, two Data Firehose streams for usage and audit, and Managed Prometheus, whose alerts go to SNS. Auto Scaling tells ECS how many large-1 tasks to run. Operators come in through Verified Access and an internal load balancer. A table lists eleven settings with what AWS does and what this system needs.](docs/deployment.png)

**The lesson has not been deployed. This is how it would run**, on AWS, in one region with three zones. Every fact about AWS links the page it comes from. The pages were read
in December 2026.

**One cluster for everything: Amazon ECS on [Managed Instances](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ManagedInstances.html).** AWS starts and patches
the machines, and [GPU types are among them](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/managed-instances-instance-types.html). Fargate would be simpler, but
it [has no GPUs](https://docs.aws.amazon.com/decision-guides/latest/decision-guides/choosing-aws-container-service.html). It is also wrong for the gateway and the router: they
hold streams for minutes, and Fargate stops a container [at most 120 s](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html) after the
signal. A team that already runs Kubernetes would take EKS. There the router of this lesson would be an endpoint picker, and AWS has [a guide for the GPU
machines](https://docs.aws.amazon.com/eks/latest/best-practices/aiml-compute.html).

| In the lesson | On AWS |
|---|---|
| `CustomerDoor`, [gateway.py](serving/gateway.py) | an ECS service with a task in each zone, behind an Application Load Balancer. The balancer counts requests at best. It cannot do the router's work |
| [router.py](serving/router.py) | an ECS service of its own. It asks [AWS Cloud Map](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-discovery.html) for every model server and calls each one directly, because it needs one entry for each. DNS would give it [eight at most](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-discovery.html). That page does not name Managed Instances: try it before you build on it |
| [engine.py](serving/engine.py) | two ECS services with a GPU, `large-1` and `small-1`. A real serving program takes the place of `ModelServer` |
| `WeightsStore` | an S3 bucket with one path for each version, copied to the fast local disk at every start, and Amazon ECR for the images. [The layers of an image lie in S3 as well](https://docs.aws.amazon.com/AmazonECR/latest/userguide/vpc-endpoints.html), so a network without internet needs an endpoint for S3 too |
| `Fleet`, servers in reserve | On-Demand Capacity Reservations, one in each zone. ECS can [use them first and buy other machines after that](https://docs.aws.amazon.com/boto3/latest/reference/services/ecs/client/describe_capacity_providers.html) |
| `Autoscaler` | Application Auto Scaling on the router's own number, requests inside for each server. That is the kind of number [AWS recommends](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/capacity-autoscaling-best-practice.html): it follows the demand, and halves when the servers double |
| `Limiter` | a DynamoDB table with one item for each customer. Take and give back are [conditional writes](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/WorkingWithItems.html). "Only if enough is left" is not enough: repeated, it takes twice. The condition has to name the old value, or the id of a reservation that is not booked yet |
| `UsageLog`, the audit list | two streams of Amazon Data Firehose into two S3 buckets, so that the audit stays apart. The usage goes [as Parquet](https://docs.aws.amazon.com/firehose/latest/dev/enable-record-format-conversion.html), and Athena reads it |
| [metrics.py](serving/metrics.py) | a [collector beside each task](https://docs.aws.amazon.com/prometheus/latest/userguide/AMP-onboard-ingest-metrics-OpenTelemetry-ECS.html) for Amazon Managed Service for Prometheus. Its alerts go to [Amazon SNS, and only there](https://docs.aws.amazon.com/prometheus/latest/userguide/AMP-alertmanager-config.html) |
| [admin.py](serving/admin.py) | a small service of its own behind [Verified Access](https://docs.aws.amazon.com/verified-access/latest/ug/what-is-verified-access.html), which checks every request, and an [internal](https://docs.aws.amazon.com/verified-access/latest/ug/create-load-balancer-endpoint.html) load balancer |
| `Keys` | AWS Secrets Manager |

Defaults that matter for this system. The picture has the same rows:

| | Setting | By default | Here |
|---|---|---|---|
| 1 | [idle timeout of the load balancer](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/edit-load-balancer-attributes.html) | 60 s without a byte; 1 to 4,000 | a stream may run for hours. Dangerous is the silence before the first word. The gateway writes a comment line after 10 s, so 60 s are enough. An answer in one piece (`"stream": false`) has no sign of life |
| 2 | [deregistration delay](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-target-groups.html) of a leaving gateway | 300 s; 0 to 3,600 | above 600 s, the deadline of a chat. A job may need longer than an hour: let it ask again, or take its work from a queue |
| 3 | [stop timeout of a container](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters-managed-instances.html) | 30 s; at most 24 hours on Managed Instances | above 600 s for all who hold a stream: gateway, router, model servers. With 30 s every release cuts answers. [Protection against scale-in](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task-scale-in-protection.html) (2 hours, up to 48) lets a busy server refuse to go |
| 4 | [life of a managed instance](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/ManagedInstances.html) | drained after 14 days, its tasks go to new ones | every server is replaced at least that often. So leaving has to work without anybody watching |
| 5 | [capacity reservation](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-capacity-reservations.html) | in one zone, for one type; [the On-Demand price, used or not](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/capacity-reservations-pricing-billing.html) | the base and the servers in reserve. The reserve of example 8 is only worth its money if the machines are really there |
| 6 | [quota for GPU machines](https://docs.aws.amazon.com/ec2/latest/instancetypes/ec2-instance-quotas.html) | 0 vCPUs, for G and for P types | ask for it before you need it |
| 7 | [target tracking](https://docs.aws.amazon.com/autoscaling/application/userguide/target-tracking-scaling-policy-overview.html) | 300 s of cooldown for ECS; without data it changes nothing | "without data nothing" is what this lesson does as well. It knows no "plus two": set the least number to base and reserve, and the target lower, for example 14 instead of 18 if two of nine servers are the reserve |
| 8 | [list of servers in Cloud Map](https://docs.aws.amazon.com/cloud-map/latest/api/API_DiscoverInstances.html) | 100 in one answer, 1,000 at most | ask for up to 1,000. The list is in random order: with 100, each answer leaves out others, and servers seem to come and go. More than 1,000 need another way |
| 9 | [one item in DynamoDB](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/burst-adaptive-capacity.html) | 1,000 write units a second for one key | two writes for each request: about 500 requests a second for one customer, if a write costs one unit |
| 10 | [Firehose](https://docs.aws.amazon.com/firehose/latest/APIReference/API_BufferingHints.html) | writes after 300 s or 5 MB; [with Parquet 128 MB](https://docs.aws.amazon.com/firehose/latest/dev/enable-record-format-conversion.html) | right for bills, too late for limits |
| 11 | [a secret in a task](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/secrets-envvar-secrets-manager.html) | read when the container starts, and never again | a new key needs new tasks. Accept the old and the new key for a while, which the lesson's code does not do |

**Getting a server ready.** A [small G6e](https://docs.aws.amazon.com/ec2/latest/instancetypes/ac.html) can count on 2.5 Gbit a second, and has up to 20 for a while. 40 GB of
weights take 128 s at 2.5, 16 s at 20, and 6.4 s on a machine with 50. [S3 can give more than one machine
takes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/optimizing-performance.html). With machines of your own in an Auto Scaling group, stopped ones in a [warm
pool](https://docs.aws.amazon.com/autoscaling/ec2/userguide/ec2-auto-scaling-warm-pools.html) are cheap, but the fast local disk [is erased when a machine
stops](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/instance-store-lifetime.html), so the weights have to come again. In this lesson "in reserve" means running, with
the weights loaded.

**Spot machines** are taken back [with two minutes' notice](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/spot-best-practices.html). Batch jobs can live with that. An
answer that takes five minutes cannot, unless it moves. For a known large event there are [Capacity
Blocks](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-capacity-blocks.html), up to eight weeks ahead, but not for G types.

**What the code would still need**: the autoscaler and the operators' door read the state of gateway and router directly, because they share a process with them. As services
they need calls for that. The buckets of the limits need the shared table, and an id for each reservation, so that a repeated settle gives nothing back twice. The routers have
to find the servers. Each service needs a `/metrics` of its own, because today the gateway answers for all, and the load balancer a rule that keeps customers away from it.
With several routers each has a waiting line of its own and counts only what it has sent, so fairness between customers and the bounds hold per router and not for all. And a
router that is replaced has to finish its streams first, because nobody else knows the words.

### Alerts, and who they wake up

The conditions are PromQL, for a `/metrics` that is read every 15 seconds:

| Alert | When | Wakes somebody up? |
|---|---|---|
| Promises are broken | `sum(rate(chats_missed_total[5m])) / (sum(rate(chats_missed_total[5m])) + sum(rate(chats_kept_total[5m]))) > 0.05` for 5 minutes | yes |
| It will be too small soon | `sum(requests_inside) / sum(servers{model="large-1",state="ready"}) > 18` for 2 minutes | yes, if the autoscaler is off or at its largest number. Otherwise nobody |
| First words are slow | `histogram_quantile(0.95, sum by (le) (rate(first_word_seconds_bucket[5m]))) > 1` | in the morning |
| Nobody looks after the fleet | `max(autoscaler_seconds_since_look) > 60` | yes, at a busy hour |
| Servers are ordered and do not come | `sum(servers{model="large-1",state=~"machine\|weights\|warming"}) > 0` for 15 minutes | yes. The weights store is slow, or there are no machines |
| A server is gone | `increase(servers_gone_total[10m]) > 0` | in the morning. Two in ten minutes: at once |
| The memory goes round in circles | `sum(rate(read_again_tokens_total[5m])) / sum(rate(read_tokens_total[5m])) > 0.05` for 10 minutes | in the morning |
| The bill loses lines | `increase(usage_lost_total[10m]) > 0` | in the morning |

The numbers 18, 1 s and 5% belong to the promises and the servers of this lesson. A percentile over one minute would ring in quiet hours too (example 7).

### Runbook: first words are slow

1. **All customers, or one?** `GET /admin/usage` has the last 100 requests that have ended, each with `customer`, `prompt` and `first`. Whoever still waits is not in it: look
   at `line` and `unread` in the status. Only one customer, with very long prompts: that is no fault. A prompt of 20,000 tokens takes at least four seconds to read.
2. **Is a server gone, or on its way?** `GET /admin/status` shows the `state` and the `breaker` of each. Fewer `ready` than usual: go to 5.
3. **Is one server slow?** `pace` is how much slower than it should be its last step was. 1.0 is well. Switch the autoscaler off first (`POST /admin/autoscaler/off`): it sees
   one server too many, and may send home the one that you have just ordered. Order another one (`POST /admin/servers`), wait until it is ready, then `POST
   /admin/servers/<name>/retire`, and switch the autoscaler on again. The retired server finishes its answers. With `{"drain": false}` it goes at once, and they move.
4. **Is it one customer who fills the servers?** `GET /admin/usage` again: many lines with the same name and large `prompt`. `POST /admin/limits/<customer>` with `{"tokens":
   50000}`. Only the limit that you name changes. What runs goes on. Then talk to them.
5. **More than 18 inside for each server?** There are too few. `autoscaler.on` in the status: if it is off, find out why, and switch it on. If it is on and `want` is higher
   than what is ready, look at the states: long in `machine` means that the cloud has none, long in `weights` that the store is slow. Order by hand (`POST /admin/servers`)
   with the autoscaler off, or it takes the extra server back, after five quiet minutes at the latest. Switch it on again when the rush is over: until then nobody replaces a server that dies. **Help comes in four minutes**, so do 6 now.
6. **Win time**, the cheapest first: hold back batch work (`POST /admin/limits/night-jobs` with `{"running": 1}`), switch on the smaller model if it is a setting that you have
   prepared, and lower the limits of the largest customers.
7. **Fewer than 18 inside, and still slow?** Look at the cache: `cached_tokens_total` against `read_tokens_total`. If the share fell at a certain minute, somebody has changed
   the top of a common prompt (a date is enough), or new servers have come and know nothing yet. The second cures itself.
8. **`put_back_total` grows all the time?** Answers have become longer, and the memory is too full. More servers help now, and a larger `keep_free` in the next release.
9. **`line` is above zero although servers have room?** The bounds hold requests back. If these are long prompts, that is what the bounds are for.
10. **Do not** restart servers that are busy: every answer on them has to be read again elsewhere. Do not raise the size of the batch: words get slower for everybody. And do
    not raise the limits.
11. **Afterwards**: which signal was the first to move, and how long before the alert? Write it down. The limit of the alert comes from there.

### Rolling out new weights or a new version

A new version of the weights is a new model: it has other answers, perhaps other step times, and its servers start with an empty memory.

1. **Publish it under a new name**, and never write over the old files. A server that starts at that moment would get a mixture of both.
2. **Measure one server of it** with invented prompts: `F`, `R`, `W`, the memory of one token. Put them into [settings.py](serving/settings.py) and compute the plan again. A
   version that is a tenth slower needs more servers, and that is better known before.
3. **Put servers of the new version beside the old ones**, and give them one request in a hundred, then more. Compare the promises *and* the answers, each by version.
4. **An answer that has begun stays with its version**, also when its server dies. The router does this by the name of the model
   (`test_an_answer_that_has_begun_never_changes_the_model`). Keep two servers of the old one until its last answer has ended.
5. **Replace one server at a time**, with the autoscaler off. Until you switch it on again at the end, nobody replaces a server that dies and nobody orders one when more
   people come: stay beside it, and silence the alert "Nobody looks after the fleet". For each: order the new one, wait until it is ready, let the old one finish. Each takes 4 minutes to start and up to 10 to
   finish. For nine servers that is between 36 minutes and a little more than two hours, with one server more than usual.
6. **Expect a cold cache.** For some minutes a new server reads everything itself. Do it in a quiet hour.
7. **Going back is the same way in the other direction.** It takes as long. So keep some old servers for a day.

This lesson knows two models and no versions: the router has no share for a new one. It would need a third name, and a rule for which request gets it. What it has is the care
for the format: a field that only the next version of a service knows is ignored (`test_an_end_with_a_field_of_the_next_version_is_an_end`).

### Draining

"This server goes" means four things, in this order: it gets nothing new; its answers finish; after ten minutes the rest moves to other servers; then the process ends.
`retire` does that, and so does the autoscaler. Three rules:

* **Order first, retire after that.** The door refuses to retire the last server of a model that is ready (409 `last_one`).
* **Who waits for whom?** The time for finishing has to be longer than the deadline of a chat, and the patience of whatever stops the process longer than that. Here both are
  600 s, so the longest chat may just move at its end. Take a minute more in production.
* **Router and gateway drain as well.** They hold streams. A gateway that stops at once cuts every answer that runs through it.

### Load testing without hurting anybody

1. **Never against the fleet that serves customers.** One server, taken out of it, tells you most: how you get from one to eight is a table in example 11.
2. **Send requests at random times and do not wait for answers.** A script with 20 users who ask, wait and ask again slows down when the server does, and never shows the jam.
3. **Use the lengths of your own log**, with the tail: prompt, cached part, answer. Averages lie (example 11). Take counts and not prompts, because prompts are private. Invent
   the words.
4. **Every prompt has to be different where real ones are.** A test that sends one prompt a thousand times measures the cache: the second time the first word came after 22 ms
   and not 162 (example 1).
5. **Go up in small steps**, ten minutes each. Write down useful answers, first word, pace and requests inside. Stop when 5% of the promises are broken. The number inside just
   before that is your target.
6. **Then the three hard tests**: kill the server in the middle, send a book, let the crowd double within a minute.
7. **Put an end to it.** A test with a forgotten stop costs money until somebody looks: a customer of its own, with a limit in tokens, and a time after which its login ends.
8. **A provider's API is not a place for load tests.** You would test your quota, and pay for it.

## API

Customers use port 18160, operators a free port of their own, both with `Authorization: Bearer <login>`. The logins are different. The samples come from the running server.

| Door | Request | What it does |
|---|---|---|
| gateway | `POST /v1/answers` `{"prompt","beginning","largest","stream","job","or_smaller"}` | an answer. Only `prompt` is needed. `beginning` is the name of a published one, `largest` the most words the answer may have (without it 2,000, and 1,000 in `make run`; so many are taken from the limit until the end), `stream` is true unless you say no, `job` makes it less urgent, `or_smaller: false` refuses the smaller model |
| gateway | `GET /v1/usage` | what this customer has used, and what is left of the limit |
| gateway | `GET /health`, `GET /metrics` | without a login. `/metrics` belongs on an internal network |
| admin, viewer | `GET /admin/status`, `/admin/orders`, `/admin/usage`, `/admin/audit` | every server; what the autoscaler has done and why; the last 100 requests in numbers; every order of a person, and who was turned away |
| admin, operator | `POST /admin/servers` `{"model"}` | order one more. `large-1` if nothing is named |
| admin, operator | `POST /admin/servers/<name>/retire` `{"drain"}` | let one go. `false` moves its answers at once |
| admin, operator | `POST /admin/autoscaler/on`, `/admin/autoscaler/off` | may it order and retire? |
| admin, operator | `POST /admin/limits/<customer>` `{"tokens","requests","running"}` | limits of one customer, null for none. What is not named stays, and nobody gets a full bucket by a change |
| lab | `POST /admin/lab/kill` `{"server"}`, `/lab/slow` `{"server","times"}`, `/lab/weights` `{"times","up"}`, `/lab/usage` `{"up"}` | breaks something |

```text
POST /v1/answers   {"prompt": "tell me about the sea and write 2 words", "largest": 20}         (mia)
200   Content-Type: text/event-stream   X-Request-Id: r-cf2e1f607867447a
event: word
data: {"n": 1, "word": "rala"}

event: word
data: {"n": 2, "word": "dezu"}

event: end
data: {"id": "r-cf2e1f607867447a", "finish": "stop", "model": "large-1", "prompt_tokens": 9, "cached_tokens": 0, "words": 2, "moves": 0}

POST /v1/answers   {"beginning": "assistant", "prompt": "hello write 3 words", "stream": false}   (noor, after mia has asked the same)
200   {"id": "r-e306295b24930467", "finish": "stop", "model": "large-1", "prompt_tokens": 304, "cached_tokens": 300, "words": 3, "moves": 0,
       "answer": "fiyo noxi kata"}

GET /v1/usage                                                                                    (mia)
200   {"customer": "mia", "requests": 2, "used": 318, "cached": 0, "written": 5, "tokens_a_minute": 60000, "tokens_left": 59906, "running": 0}

POST /admin/lab/kill   {"server": "large-1-1"}      (mia waits for a story of 400 words)         (oscar, operator)
200   {"killed": "large-1-1"}
      and the story comes all the same:
      {"id": "r-05c599f003848bc9", "finish": "stop", "model": "large-1", "prompt_tokens": 6, "cached_tokens": 0, "words": 400, "moves": 1,
       "answer": "fime huta lema hula ..."}

GET /admin/orders                                                                                (vera, viewer)
200   {"orders": [{"at": 1798592901.228, "what": "order", "server": "large-1-3", "signal": "inside", "value": 1.0}]}

POST /admin/lab/kill   {"server": "large-1-2"}                                                   (vera, viewer)
403   {"error": "role", "message": "this needs the role operator"}
```

(Long lines are broken here, and the story is cut.) `write 2 words` at the end of a prompt fixes the length of the answer, because this model only pretends. Without it the
length is a surprise, as in real life.

A stream that has nothing to say for ten seconds begins with status 200 and a comment line (`:`), and sends another one every ten seconds. An error after that stands in the
last event and not in the status.

| Status | `error`, or `finish` in the last event |
|---|---|
| 200 | `stop` (the model has said everything), `length` (cut at the largest answer). A stream that has begun can still end with `busy`, `full`, `interrupted`, `too_late` or `lost` |
| 400 | `bad_request`: no JSON, an unknown field, a prompt that is empty or no text, a broken header, two lengths that differ. Mostly with a `message` |
| 401 | `login`, `login_expired`. Between services `unsigned`, `old_signature`, `repeated` |
| 403 | `role` (operators) |
| 404 | `no_such_page`. For operators also `no_such_server`, `no_such_model` |
| 409 | operators: `last_one` (order another one first), `too_many` (twice as many servers as the autoscaler may have) |
| 411 | `length_required`: a body in chunks |
| 413 | `body_too_large` (above 600,000 bytes), `too_long` (prompt and largest answer do not fit into any server), `larger_than_limit` (they are more than a whole minute of this customer's tokens) |
| 414, 431 | `bad_request`: a first line or headers that are too long |
| 429 | `token_limit`, `request_limit`, `running_limit`, with `Retry-After` |
| 499 | `closed`: only in the log and the metrics. The customer has left |
| 500 | `internal`: a mistake in the code. The trace is in the log |
| 501 | `not_supported`: another method than `GET` and `POST` |
| 503 | `busy` (nobody had time), `full` (only if the servers refuse when full), `lost` (the router is gone), `interrupted` (nobody could go on), with `Retry-After`. `usage_away` (the store of the usage log) |
| 504 | `too_late`: the ten minutes of a chat are over |
| 505 | `bad_request`: another version of HTTP |

**Who pays?** Whoever got an answer, and whoever left: the prompt, and the words that were written. Cached tokens count in full. Whoever got no word pays nothing, whatever the
reason was, unless they hung up. What is refused at the door costs nothing.

## How to run

Python 3.12. Nothing to install for the service. The tests need `pytest`, the coverage `pytest-cov`. From this folder:

```bash
make test        # unit, integration (real HTTP on free ports) and regression tests
make examples    # every worked example, with its checks (about two minutes with four processors)
make run         # the service on 127.0.0.1:18160 (Ctrl-C stops it)
make run-all     # the examples, then a smoke check against the server on 127.0.0.1:18160
make load-test   # the simulated day, then a short real HTTP run (two to three minutes)
make golden      # regenerate tests/regression/golden/*.json after an intended change
make coverage    # line coverage of all suites
```

`SEEDS=8 make examples` does everything with twice as many crowds, except the first table of example 3. The claims have to hold for them as well.

`make run` is a small system that you can fill by hand: two servers `large-1` with 6,000 tokens of memory, one `small-1`, new servers after 12 seconds, at most four. In
another terminal:

```bash
. .run/env           # API, ADMIN; MIA, NOOR, NIGHT (batch work); VIEWER, OPERATOR
ask()   { curl -sN -H "Authorization: Bearer $1" -d "$2" "$API/v1/answers"; echo; }
look()  { curl -s -H "Authorization: Bearer $VIEWER" "$ADMIN/$1"; echo; }
order() { curl -s -H "Authorization: Bearer $OPERATOR" -d "${2:-}" "$ADMIN/$1"; echo; }

ask $MIA '{"prompt": "tell me about the sea and write 20 words"}'       # word by word

LONG="$(seq -s ' ' 2000)"                                               # 2,000 tokens to read
ask $MIA  "{\"prompt\": \"$LONG write 3 words\", \"stream\": false}"    # 0 cached
ask $MIA  "{\"prompt\": \"$LONG write 3 words\", \"stream\": false}"    # 2,000 cached
ask $NOOR "{\"prompt\": \"$LONG write 3 words\", \"stream\": false}"    # 0 cached: the blocks have other names

# Paste the next five lines at once: the story takes six seconds.
ask $MIA '{"prompt": "a long story write 300 words", "stream": false}' > .run/story &
sleep 2; look status                                                    # which server has it "inside"?
BUSY=$(look status | python3 -c 'import json,sys; print(next((s["name"] for s in json.load(sys.stdin)["servers"] if s.get("inside")), ""))')
order lab/kill "{\"server\": \"$BUSY\"}"
wait; cat .run/story                                                    # 300 words, "moves": 1
look orders                                                             # and a new server is on its way

order limits/noor '{"tokens": 500}'
ask $NOOR '{"prompt": "hello write 5 words", "largest": 400}'
ask $NOOR '{"prompt": "hello write 5 words", "largest": 400}'           # again: what was not used has come back
ask $NOOR '{"prompt": "hello write 5 words", "largest": 900}'           # larger_than_limit
curl -s $API/metrics | grep -E '^(chats_|moved|cached|requests_inside)'
```

## Tests

| Suite | Tests | What it covers |
|---|---|---|
| `make test-unit` | 336 | every part alone: the step, the memory, the line, the score, the limits; the formulas against the simulation; the crowds |
| `make test-integration` | 178 | the whole service over real HTTP: streams, logins, limits, broken requests, the failure tests; and 80 random histories |
| `make test-regression` | 205 | every golden file, every claim, this README, and one test for each bug in the list below |

* **Random histories** ([test_histories.py](tests/integration/test_histories.py)): requests, customers who leave, dead and slow servers, servers that come and go, with rules
  that nobody would choose together. After every single event the books are added up again from outside: no memory above its limit, every word once and in order, one end for
  each request, every token given back, nothing cached that belongs to somebody else. Eight broken programs show that these checks would see it.
* **No test depends on speed.** The clock moves by hand, also over real sockets.

Bugs that were in this lesson while it was written. Each has a test with its name, and most would be bugs in a real system too:

| Test | What was wrong |
|---|---|
| `test_bug_a_lost_answer_was_sent_back_to_the_dead_server`, `test_bug_a_lost_answer_stood_in_the_line_of_its_customer` | the dead server looked like the emptiest one; and a long answer blocked the other questions of its customer |
| `test_bug_four_books_took_all_places_in_front_of_a_server` | places were counted in requests. Long prompts have a bound of their own now |
| `test_bug_jobs_sat_on_the_places_of_the_chats` | first in line did not mean first at the server |
| `test_bug_patience_ended_a_request_that_a_server_was_reading` | long prompts were read and thrown away |
| `test_bug_whom_nobody_had_time_for_paid_for_the_prompt`, `test_bug_whoever_got_nothing_paid_for_the_prompt` | a refusal, or a dead server, cost as much as an answer |
| `test_bug_a_server_that_was_taken_out_did_not_say_how_far_it_was` | words were written, and paid for, twice |
| `test_bug_all_words_were_out_and_the_answer_was_cut` | a death between the last word and the end |
| `test_bug_a_dead_router_took_the_number_of_words_with_it` | nobody paid for what was written |
| `test_bug_reading_in_pieces_broke_the_promise_all_the_same` | 500 tokens in every step are 100 ms on top of the words |
| `test_bug_a_job_was_put_back_although_that_did_not_help`, `test_bug_jobs_were_sent_away_for_what_they_might_need_one_day` | jobs left, and the chat still had no room |
| `test_bug_one_large_job_held_up_all_chats`, `test_bug_a_large_job_was_passed_for_ever` | the turn of a job that did not fit stopped everybody; and the other side of it |
| `test_bug_whoever_asked_one_after_the_other_lost_every_debt` | the fair line forgot an account with the last request |
| `test_bug_servers_that_leave_still_shared_the_load` | the autoscaler counted servers that were about to go |
| `test_bug_the_autoscaler_came_back_with_the_news_of_yesterday` | switched on again, it sent a server home at once |
| `test_bug_read_again_counted_what_nobody_had_read`, `test_bug_what_a_dead_server_had_read_was_not_read_again` | too much in "read again", and too little |
| `test_bug_a_customer_was_told_that_more_was_cached_than_was_asked` | somebody's own prompt, found again after being put back, looked like a gift |
| `test_bug_an_answer_went_on_at_another_model` | begun by the smaller model, and ended by the large one |
| `test_bug_a_chat_that_was_lost_without_a_word_was_not_offered_to_the_smaller_model` | its clock had rung already |
| `test_bug_a_server_that_was_well_again_got_one_request_a_minute` | the breaker waited for the end of an answer. The first word proves as much |
| `test_bug_a_new_limit_in_tokens_filled_the_bucket_of_requests` | changing one limit gave a fresh minute of the other |
| `test_bug_the_patience_with_a_job_kept_its_prompt_for_hours` | a cancelled event still held 5,000 words |
| `test_bug_a_mistake_in_one_look_was_the_last_look` | after one exception no dead server was ever noticed |
| `test_bug_a_new_report_made_the_router_forget_what_a_server_was_reading` | the next question of a talk went to a server that knew nothing |
| `test_bug_leaps_left_steps_out_of_the_table` | twenty equal steps were one line in example 1 |
| `test_bug_an_answer_in_one_piece_was_taken_for_a_cut_one` | a JSON answer without an end of line |
| `test_bug_a_job_that_waited_for_three_minutes_died_of_silence` | nobody said "still here" between the services |
| `test_bug_a_login_that_had_ended_was_good_again_after_a_restart` | every process began at time 0 |
| `test_bug_a_server_that_hung_stayed_for_minutes` | a report had the patience of an answer |
| `test_bug_a_field_that_nobody_knew_kept_a_request_inside_for_ever` | a thread died, and the tokens stayed taken |
| `test_bug_one_byte_too_many_hid_that_the_customer_had_left` | the server wrote on for nobody |
| `test_bug_a_client_that_sent_one_byte_a_second_kept_its_thread` | each byte began the patience again |
| `test_bug_a_long_prompt_was_split_while_everybody_waited` | half a megabyte was parsed under the one lock |
| `test_bug_half_a_character_was_a_mistake_of_the_server` | `"\ud800"` was a 500 |
| `test_bug_the_clock_ran_away_from_a_customer_who_hangs_up` | the clock of the test did not wait for the server to notice |
| `test_bug_a_crowd_that_came_at_once_got_no_connection` | only five connections could wait to be accepted |
| `test_bug_the_95th_percentile_was_the_96th` | rounding |
| `test_bug_ctrl_c_twice_in_a_simulation_hung_for_ever` | an impatient person could not stop `make examples` |
| `test_bug_from_the_1024th_open_file_on_everybody_had_left` | `select` cannot look at file 1,024 and above, and that was taken for a caller who has gone |
| `test_bug_a_crowd_had_healthy_servers_thrown_out`, `test_bug_whoever_waited_looked_fifty_times_a_second` | waiting threads kept the process so busy that reports came late, and servers that were writing were taken out |
| `test_bug_a_long_prompt_that_was_let_in_got_lost_inside` | a prompt in Hindi was twice as long between the services, and the published beginning came on top: refused there for ever |
| `test_bug_a_server_without_a_port_took_the_place_of_a_good_one` | it counted as ready before its door was open |
| `test_bug_what_an_operator_had_replaced_was_replaced_once_more` | the autoscaler did not see the replacement |
| `test_bug_somebody_who_had_words_paid_nothing_for_the_prompt` | a server without room broke off after the first word |
| `test_bug_an_end_with_a_new_name_left_the_customer_without_an_answer` | a router that is a version ahead |
| `test_bug_a_log_that_nobody_read_stopped_everything` | the line was written under the one lock, into a pipe that was full |
| `test_bug_the_names_of_all_blocks_were_hashed_while_everybody_waited` | the first use was under the lock |
| `test_bug_a_client_that_broke_off_looked_like_a_mistake` | twenty lines of error output for a page that was closed |
| `test_bug_a_report_with_a_new_field_took_every_server_out` | the router could not read what the next version of a server sent |
| `test_bug_a_server_that_writes_and_does_not_report_filled_the_memory_of_the_router` | what had ended was forgotten only when a report came |

## Common mistakes

1. **Counting requests.** One can cost a hundred times another. Count tokens at the door, and requests inside at the servers.
2. **Reading long prompts in pieces and stopping there.** Those who come next still wait behind them. The order of reading has to change too.
3. **Taking the usual alarm limits**: "80% of the memory", "two in the queue", "GPU at 90%". Load one server until it just keeps its promise, and read its gauges.
4. **Ordering servers when people wait already.** They come minutes later. Something has to stand ready: a server, or batch jobs that can give way.
5. **Putting something that changes at the top of a prompt**: the date, the name, a random number. Nothing after it can be found in the cache. Put it at the end.
6. **Allowing answers of any length.** The reserve for them blocks the customer's own next request.
7. **Looking at one percentile alone.** The first word counts only those who got one.

## Limits of this model

* **No real GPU.** The step is a straight line in three numbers. On a real server a word also costs more when the prompts in the batch are long. Here it does not, so long
  conversations are too cheap.
* **No quality.** The page counts promises. Whether the smaller model, or any model, gives good answers has to be measured in another way.
* **One word is one token**, and the limits count a prompt token and a word alike.
* **One server is one machine with one model.** A model that is split over several GPUs or machines starts and dies as a whole, and its steps have other costs. Guessing
  several words at once (speculative writing), and reading and writing on separate servers, are not built here.
* **In the simulations the router knows everything at once**: the memory of every server (except in the table about old reports) and every death. Orders for new servers always
  succeed. Hops take no time.
* **One router and one gateway.** Several of them are described and not measured. The largest fleet at a steady load has eight servers.
* **Few crowds.** Four for most numbers, eight where a server dies, three for the table of single steps of the day, two for the autoscalers of example 7, one for the first
  table of example 3. `SEEDS=8` gives more of them, except in the last.
* **The promise decides many results**: the best batch, the limit of a step, the plan, the alarms. With other promises compute them again.

A later lesson of this series, the model serving platform, will build on this one: many models and versions, and the way from a file with weights to a service that customers
use.

## Further reading

The pages under [Real-world examples](#real-world-examples), the lessons named at the [top](#model-serving-capacity-python), and [latency percentiles and capacity
planning](../latency-percentiles-capacity-planning/) (why a p95 needs so many requests, and the same planning for ordinary servers), [tenant placement](../tenant-placement/)
(which customer lives on which server), [cell-based architecture](../cell-based-architecture/) (where to go at 100x), [metastable failures](../metastable-failures/) (why a
line that never gets shorter can outlive its cause) and [graceful degradation](../graceful-degradation/) (the smaller model is one kind of it).

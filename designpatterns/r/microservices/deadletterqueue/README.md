# Dead Letter Queue (R)

**What it is.** A *poison message* can never be processed as it is (bad data, a product
that does not exist, a bug). Retrying it forever wastes work and, in an ordered queue,
blocks everything behind it. `RetryingConsumer` gives each message at most `max_attempts`
deliveries; a failed message goes back to the **tail** of the `WorkQueue`, so the messages
behind it keep flowing. When the last attempt fails, the message moves to the
`DeadLetterQueue` with the error message and the attempt count. Once the cause is fixed,
`redrive()` puts the messages back with a fresh attempt budget.

```text
WorkQueue --> RetryingConsumer --ok--> acked
   ^                |
   +---- retry -----+--- last attempt failed ---> DeadLetterQueue --redrive--+
   +--------------------------------------------------------------------------+
```

Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`. A real broker also waits between
attempts; here everything is synchronous.

## Trade-offs

| Pros | Cons |
|---|---|
| One bad message cannot stall the queue or burn CPU forever | Retrying at the tail gives up strict ordering |
| Failures are kept with their reasons for a human to look at | Someone must watch the DLQ (alert on its depth) |

## API

| Name | Purpose |
|---|---|
| `WorkQueue$new()`: `publish(message_id, body)`, `depth()`, `take()`, `requeue(message)` | Queue of `list(message_id, body, attempts)` |
| `DeadLetterQueue$new()`: `entries()`, `size()`, `add(letter)`, `redrive(into)` | Dead letters are `list(message_id, body, reason, attempts)` |
| `RetryingConsumer$new(queue, dead_letters, handler, max_attempts)`: `process_next()`, `drain()`, `acked()` | Deliveries are `list(message_id, outcome, attempt)`, outcome `"acked"`, `"retried"` or `"dead_lettered"`; `max_attempts < 1` → `invalid_argument_error` |

The handler is `function(message)`; signalling an error means failure and its message
becomes the dead letter's `reason`. `message$attempts` is the current attempt (1-based).

## Usage

```r
queue <- WorkQueue$new()
dlq <- DeadLetterQueue$new()
consumer <- RetryingConsumer$new(queue, dlq, function(m) {
  if (m$body == "poison") stop("cannot process poison")
}, max_attempts = 3)
queue$publish("m1", "poison")
queue$publish("m2", "hello")
consumer$drain()
consumer$acked()          # "m2"
dlq$entries()[[1]]$attempts # 3
```

## Common mistakes

* Retrying the head message in place, so one poison message blocks the queue.
* Redriving without fixing the cause, or with the old attempt count.
* No alert on the DLQ, so it fills up unnoticed.
* Dead-lettering transient failures after one attempt.

## How to run

`deadletterqueue.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/deadletterqueue/deadletterqueue.R
```

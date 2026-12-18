# Messaging

Author: Animesh Kumar Dubey

Five lessons on asynchronous messaging. The core [Message queue](../message-queue/README.md)
lesson builds a partitioned log and an SQS-style queue; this section goes into how
the two most common brokers route and replicate messages, what "exactly once" can
and cannot mean, where failed messages should go, and how a slow consumer pushes
back on a fast producer. Each lesson reproduces the failure first (lost, duplicated
or reordered messages, a stuck queue, a memory blow-up) and then measures the fix.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Kafka partitions and consumer groups](kafka-partitions-consumer-groups/README.md) | Java 21 | A Kafka-style log: segments, compaction, acks and the ISR, idempotent producers, assignors, rebalances and consumer lag |
| [RabbitMQ routing](rabbitmq-routing/README.md) | Python 3.12 | Exchanges and bindings, dead-letter retry loops, durability and confirms, quorum queues and prefetch |
| [Exactly-once processing](exactly-once/README.md) | Rust | Why exactly-once delivery is impossible, and how idempotent producers, transactions and dedupe give an exactly-once effect |
| [Dead-letter queues](dead-letter-queues/README.md) | Node.js 22 | Classifying failures, retry topics vs head-of-line blocking, the DLQ envelope, safe redrive and DLQ storms |
| [Back-pressure](back-pressure/README.md) | Go | Bounded queues, block and drop policies, credits and windows, AIMD and adaptive concurrency limits |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Kafka partitions and consumer groups**: the log-based broker in depth.
2. **RabbitMQ routing**: the queue-based broker and its routing model.
3. **Exactly-once processing**: what both brokers can promise, and how to build the rest.
4. **Dead-letter queues**: what to do with the messages that still fail.
5. **Back-pressure**: keeping producers from overrunning consumers.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/messaging/kafka-partitions-consumer-groups     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Message queue](../message-queue/README.md): a partitioned log, consumer groups and an
  SQS-style queue with a dead-letter queue.
* [Notification service](../notification-service/README.md): an asynchronous pipeline with
  retries, a dead letter queue and an exactly-once effect.
* [Payment system](../payment-system/README.md): idempotency and an outbox where a
  duplicate costs money.
* [Rate limiting](../rate-limiting/README.md): the token bucket behind many back-pressure policies.

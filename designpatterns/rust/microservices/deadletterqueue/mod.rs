//! # Dead Letter Queue
//!
//! Some messages can never be processed as they are: malformed data, a
//! product that does not exist, a bug the message happens to trigger.
//! Retrying such a *poison message* forever wastes work and, if the queue is
//! processed in order, blocks every message behind it.
//!
//! [`RetryingConsumer`] gives each message at most `max_attempts` deliveries.
//! A failed message goes back to the **tail** of the [`WorkQueue`], so the
//! messages behind it are processed meanwhile. When the last attempt fails,
//! the message moves to the [`DeadLetterQueue`] with the error and the
//! attempt count. After the bug is fixed, [`DeadLetterQueue::redrive`] puts
//! the messages back with a fresh attempt budget.
//!
//! As with `OutboxRelay::run_once`, the consumer does not own the queues:
//! they are passed to every call, so the caller can keep publishing,
//! inspecting and redriving between calls. A real broker (SQS, RabbitMQ,
//! Kafka with a DLQ topic) also waits between attempts; here everything is
//! synchronous.
//!
//! ```
//! use designpatterns::microservices::deadletterqueue::*;
//! let (mut queue, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
//! let mut consumer = RetryingConsumer::new(
//!     |m: &QueueMessage| if m.body == "poison" { Err("cannot process poison".to_string()) } else { Ok(()) },
//!     3,
//! )
//! .unwrap();
//! queue.publish("m1", "poison");
//! queue.publish("m2", "hello");
//! consumer.drain(&mut queue, &mut dlq);
//! assert_eq!(consumer.acked(), ["m2"]);
//! assert_eq!(dlq.entries()[0].attempts, 3);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::collections::VecDeque;
use std::fmt;

/// `max_attempts` was 0.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidMaxAttempts;

impl fmt::Display for InvalidMaxAttempts {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("max attempts must be at least 1")
    }
}

impl std::error::Error for InvalidMaxAttempts {}

/// A message in the work queue; `attempts` counts deliveries so far (the
/// handler sees the current one, 1-based).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QueueMessage {
    /// Message id.
    pub message_id: String,
    /// Payload.
    pub body: String,
    /// Deliveries so far.
    pub attempts: u32,
}

/// A message that used up its attempts, with the last error.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeadLetter {
    /// Message id.
    pub message_id: String,
    /// Payload.
    pub body: String,
    /// The handler's last error.
    pub reason: String,
    /// Deliveries made.
    pub attempts: u32,
}

/// What happened to one delivery.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    /// The handler succeeded; the message is gone.
    Acked,
    /// The handler failed; the message went back to the tail of the queue.
    Retried,
    /// The handler failed on the last attempt; the message is in the DLQ.
    DeadLettered,
}

impl Outcome {
    /// `"acked"`, `"retried"` or `"dead_lettered"`, as in the fixtures.
    pub fn as_str(self) -> &'static str {
        match self {
            Outcome::Acked => "acked",
            Outcome::Retried => "retried",
            Outcome::DeadLettered => "dead_lettered",
        }
    }
}

/// The result of [`RetryingConsumer::process_next`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Delivery {
    /// Message id.
    pub message_id: String,
    /// What happened.
    pub outcome: Outcome,
    /// Which attempt this was (1-based).
    pub attempt: u32,
}

/// A FIFO of messages waiting to be processed.
#[derive(Debug, Default, Clone)]
pub struct WorkQueue {
    messages: VecDeque<QueueMessage>,
}

impl WorkQueue {
    /// An empty queue.
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds a message at the tail. The same id may be published twice
    /// (at-least-once delivery upstream).
    pub fn publish(&mut self, message_id: &str, body: &str) {
        self.messages.push_back(QueueMessage {
            message_id: message_id.into(),
            body: body.into(),
            attempts: 0,
        });
    }

    /// Number of messages waiting.
    pub fn depth(&self) -> usize {
        self.messages.len()
    }

    /// Removes and returns the head.
    pub fn take(&mut self) -> Option<QueueMessage> {
        self.messages.pop_front()
    }

    /// Puts a message back at the tail, keeping its attempt count.
    pub fn requeue(&mut self, message: QueueMessage) {
        self.messages.push_back(message);
    }
}

/// Messages that failed `max_attempts` times, in the order they died.
#[derive(Debug, Default, Clone)]
pub struct DeadLetterQueue {
    entries: Vec<DeadLetter>,
}

impl DeadLetterQueue {
    /// An empty dead letter queue.
    pub fn new() -> Self {
        Self::default()
    }

    /// Parks a dead letter.
    pub fn add(&mut self, letter: DeadLetter) {
        self.entries.push(letter);
    }

    /// The dead letters, oldest first.
    pub fn entries(&self) -> &[DeadLetter] {
        &self.entries
    }

    /// Number of dead letters.
    pub fn size(&self) -> usize {
        self.entries.len()
    }

    /// Moves every dead letter back to `into` with a fresh attempt budget and
    /// returns how many. Call it after fixing the cause; otherwise the
    /// messages simply die again.
    pub fn redrive(&mut self, into: &mut WorkQueue) -> usize {
        let count = self.entries.len();
        for letter in self.entries.drain(..) {
            into.requeue(QueueMessage {
                message_id: letter.message_id,
                body: letter.body,
                attempts: 0,
            });
        }
        count
    }
}

/// Delivers messages to a handler with at most `max_attempts` tries each.
/// The handler returns `Err(reason)` to fail.
pub struct RetryingConsumer<H> {
    handler: H,
    max_attempts: u32,
    acked: Vec<String>,
}

impl<H: FnMut(&QueueMessage) -> Result<(), String>> RetryingConsumer<H> {
    /// A consumer with the given attempt budget.
    ///
    /// # Errors
    /// [`InvalidMaxAttempts`] if `max_attempts` is 0.
    pub fn new(handler: H, max_attempts: u32) -> Result<Self, InvalidMaxAttempts> {
        if max_attempts < 1 {
            return Err(InvalidMaxAttempts);
        }
        Ok(RetryingConsumer {
            handler,
            max_attempts,
            acked: Vec::new(),
        })
    }

    /// Delivers the head message of `queue` once; `None` if it is empty.
    pub fn process_next(
        &mut self,
        queue: &mut WorkQueue,
        dead_letters: &mut DeadLetterQueue,
    ) -> Option<Delivery> {
        let mut message = queue.take()?;
        message.attempts += 1;
        let delivery = |outcome| Delivery {
            message_id: message.message_id.clone(),
            outcome,
            attempt: message.attempts,
        };
        match (self.handler)(&message) {
            Ok(()) => {
                let d = delivery(Outcome::Acked);
                self.acked.push(message.message_id);
                Some(d)
            }
            Err(reason) if message.attempts >= self.max_attempts => {
                let d = delivery(Outcome::DeadLettered);
                dead_letters.add(DeadLetter {
                    message_id: message.message_id,
                    body: message.body,
                    reason,
                    attempts: message.attempts,
                });
                Some(d)
            }
            Err(_) => {
                // Back of the queue, not the front: the messages behind a
                // poison message keep flowing while it waits for its next attempt.
                let d = delivery(Outcome::Retried);
                queue.requeue(message);
                Some(d)
            }
        }
    }

    /// Processes until `queue` is empty and returns every delivery in order.
    /// Always terminates: each message is acked or dead-lettered within
    /// `max_attempts` deliveries.
    pub fn drain(
        &mut self,
        queue: &mut WorkQueue,
        dead_letters: &mut DeadLetterQueue,
    ) -> Vec<Delivery> {
        std::iter::from_fn(|| self.process_next(queue, dead_letters)).collect()
    }

    /// Ids of successfully processed messages, in order.
    pub fn acked(&self) -> &[String] {
        &self.acked
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn poison(m: &QueueMessage) -> Result<(), String> {
        if m.body.starts_with("poison") {
            return Err(format!("cannot process {}", m.body));
        }
        Ok(())
    }

    fn d(id: &str, outcome: Outcome, attempt: u32) -> Delivery {
        Delivery {
            message_id: id.into(),
            outcome,
            attempt,
        }
    }

    #[test]
    fn success_is_acked() {
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        let mut c = RetryingConsumer::new(poison, 3).unwrap();
        q.publish("m1", "hello");
        assert_eq!(
            c.process_next(&mut q, &mut dlq),
            Some(d("m1", Outcome::Acked, 1))
        );
        assert_eq!(c.process_next(&mut q, &mut dlq), None);
        assert_eq!(c.acked(), ["m1"]);
    }

    #[test]
    fn poison_is_retried_then_dead_lettered_with_its_reason() {
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        let mut c = RetryingConsumer::new(poison, 3).unwrap();
        q.publish("m1", "poison");
        assert_eq!(
            c.drain(&mut q, &mut dlq),
            [
                d("m1", Outcome::Retried, 1),
                d("m1", Outcome::Retried, 2),
                d("m1", Outcome::DeadLettered, 3)
            ]
        );
        assert_eq!(
            dlq.entries(),
            [DeadLetter {
                message_id: "m1".into(),
                body: "poison".into(),
                reason: "cannot process poison".into(),
                attempts: 3
            }]
        );
    }

    #[test]
    fn retry_goes_to_the_tail() {
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        let mut c = RetryingConsumer::new(poison, 3).unwrap();
        q.publish("bad", "poison");
        q.publish("m2", "a");
        q.publish("m3", "b");
        let ids: Vec<String> = c
            .drain(&mut q, &mut dlq)
            .into_iter()
            .map(|d| d.message_id)
            .collect();
        assert_eq!(ids, ["bad", "m2", "m3", "bad", "bad"]);
    }

    #[test]
    fn handler_sees_the_current_attempt() {
        let mut seen = Vec::new();
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        q.publish("m1", "x");
        let mut c = RetryingConsumer::new(
            |m: &QueueMessage| {
                seen.push(m.attempts);
                if m.attempts < 2 {
                    Err("not yet".to_string())
                } else {
                    Ok(())
                }
            },
            3,
        )
        .unwrap();
        c.drain(&mut q, &mut dlq);
        drop(c);
        assert_eq!(seen, [1, 2]);
    }

    #[test]
    fn redrive_returns_messages_with_a_fresh_budget() {
        let fixed = std::cell::Cell::new(false);
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        let mut c = RetryingConsumer::new(
            |m: &QueueMessage| if fixed.get() { Ok(()) } else { poison(m) },
            2,
        )
        .unwrap();
        q.publish("m1", "poison-a");
        q.publish("m2", "poison-b");
        c.drain(&mut q, &mut dlq);
        fixed.set(true);
        assert_eq!(dlq.redrive(&mut q), 2);
        assert_eq!((dlq.size(), q.depth()), (0, 2));
        assert_eq!(
            c.drain(&mut q, &mut dlq),
            [d("m1", Outcome::Acked, 1), d("m2", Outcome::Acked, 1)]
        );
        assert_eq!(dlq.redrive(&mut q), 0);
    }

    #[test]
    fn duplicate_publish_is_delivered_twice_and_one_attempt_means_no_retry() {
        let (mut q, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
        let mut c = RetryingConsumer::new(poison, 1).unwrap();
        q.publish("m1", "x");
        q.publish("m1", "x");
        q.publish("p", "poison");
        let got = c.drain(&mut q, &mut dlq);
        assert_eq!(got.len(), 3);
        assert_eq!(got[2].outcome, Outcome::DeadLettered);
        assert_eq!(dlq.size(), 1);
    }

    #[test]
    fn max_attempts_must_be_at_least_one() {
        assert!(matches!(
            RetryingConsumer::new(poison, 0),
            Err(InvalidMaxAttempts)
        ));
    }
}

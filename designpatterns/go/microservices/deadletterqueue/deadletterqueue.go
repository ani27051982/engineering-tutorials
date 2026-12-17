// Package deadletterqueue shows the Dead Letter Queue pattern.
//
// Some messages can never be processed as they are: malformed data, a
// product that does not exist, a bug the message happens to trigger.
// Retrying such a poison message forever wastes work and, if the queue is
// processed in order, blocks every message behind it.
//
// RetryingConsumer gives each message at most maxAttempts deliveries. A
// failed message goes back to the tail of the WorkQueue, so the messages
// behind it are processed meanwhile. When the last attempt fails, the message
// moves to the DeadLetterQueue with the error and the attempt count. After
// the bug is fixed, Redrive puts the messages back with a fresh budget.
//
// Everything is in memory, synchronous and not safe for concurrent use; a
// real broker (SQS, RabbitMQ, Kafka with a DLQ topic) also waits between
// attempts.
//
// Author: Animesh Kumar Dubey
package deadletterqueue

import "errors"

// ErrInvalidMaxAttempts is returned by NewRetryingConsumer for maxAttempts < 1.
var ErrInvalidMaxAttempts = errors.New("deadletterqueue: max attempts must be at least 1")

// QueueMessage is a message in the work queue; Attempts counts deliveries
// so far (the handler sees the current one, 1-based).
type QueueMessage struct {
	MessageID string
	Body      string
	Attempts  int
}

// DeadLetter is a message that used up its attempts, with the last error.
type DeadLetter struct {
	MessageID string
	Body      string
	Reason    string
	Attempts  int
}

// Outcome is what happened to one delivery.
type Outcome string

// Delivery outcomes.
const (
	Acked        Outcome = "acked"         // the handler succeeded; the message is gone
	Retried      Outcome = "retried"       // failed; back at the tail of the queue
	DeadLettered Outcome = "dead_lettered" // failed on the last attempt; now in the DLQ
)

// Delivery is the result of RetryingConsumer.ProcessNext.
type Delivery struct {
	MessageID string
	Outcome   Outcome
	Attempt   int
}

// WorkQueue is a FIFO of messages waiting to be processed.
type WorkQueue struct {
	messages []QueueMessage
}

// NewWorkQueue returns an empty queue.
func NewWorkQueue() *WorkQueue { return &WorkQueue{} }

// Publish adds a message at the tail. The same id may be published twice
// (at-least-once delivery upstream).
func (q *WorkQueue) Publish(messageID, body string) {
	q.messages = append(q.messages, QueueMessage{MessageID: messageID, Body: body})
}

// Depth is the number of messages waiting.
func (q *WorkQueue) Depth() int { return len(q.messages) }

// Take removes and returns the head; false if the queue is empty.
func (q *WorkQueue) Take() (QueueMessage, bool) {
	if len(q.messages) == 0 {
		return QueueMessage{}, false
	}
	m := q.messages[0]
	q.messages = q.messages[1:]
	return m, true
}

// Requeue puts a message back at the tail, keeping its attempt count.
func (q *WorkQueue) Requeue(m QueueMessage) { q.messages = append(q.messages, m) }

// DeadLetterQueue holds messages that failed maxAttempts times, in the order
// they died.
type DeadLetterQueue struct {
	entries []DeadLetter
}

// NewDeadLetterQueue returns an empty dead letter queue.
func NewDeadLetterQueue() *DeadLetterQueue { return &DeadLetterQueue{} }

// Add parks a dead letter.
func (d *DeadLetterQueue) Add(letter DeadLetter) { d.entries = append(d.entries, letter) }

// Entries returns a copy of the dead letters, oldest first.
func (d *DeadLetterQueue) Entries() []DeadLetter { return append([]DeadLetter{}, d.entries...) }

// Size is the number of dead letters.
func (d *DeadLetterQueue) Size() int { return len(d.entries) }

// Redrive moves every dead letter back to into with a fresh attempt budget
// and returns how many. Call it after fixing the cause; otherwise the
// messages simply die again.
func (d *DeadLetterQueue) Redrive(into *WorkQueue) int {
	n := len(d.entries)
	for _, l := range d.entries {
		into.Requeue(QueueMessage{MessageID: l.MessageID, Body: l.Body})
	}
	d.entries = nil
	return n
}

// RetryingConsumer delivers messages to a handler with at most maxAttempts
// tries each.
type RetryingConsumer struct {
	queue       *WorkQueue
	deadLetters *DeadLetterQueue
	handler     func(QueueMessage) error
	maxAttempts int
	acked       []string
}

// NewRetryingConsumer consumes from queue and parks failures in
// deadLetters. The handler returns an error to fail; its Error() becomes the
// dead letter's reason. Fails with ErrInvalidMaxAttempts if maxAttempts < 1.
func NewRetryingConsumer(queue *WorkQueue, deadLetters *DeadLetterQueue, handler func(QueueMessage) error, maxAttempts int) (*RetryingConsumer, error) {
	if maxAttempts < 1 {
		return nil, ErrInvalidMaxAttempts
	}
	return &RetryingConsumer{queue: queue, deadLetters: deadLetters, handler: handler, maxAttempts: maxAttempts}, nil
}

// ProcessNext delivers the head message once; false if the queue is empty.
func (c *RetryingConsumer) ProcessNext() (Delivery, bool) {
	m, ok := c.queue.Take()
	if !ok {
		return Delivery{}, false
	}
	m.Attempts++
	if err := c.handler(m); err != nil {
		if m.Attempts >= c.maxAttempts {
			c.deadLetters.Add(DeadLetter{MessageID: m.MessageID, Body: m.Body, Reason: err.Error(), Attempts: m.Attempts})
			return Delivery{m.MessageID, DeadLettered, m.Attempts}, true
		}
		// Back of the queue, not the front: the messages behind a poison
		// message keep flowing while it waits for its next attempt.
		c.queue.Requeue(m)
		return Delivery{m.MessageID, Retried, m.Attempts}, true
	}
	c.acked = append(c.acked, m.MessageID)
	return Delivery{m.MessageID, Acked, m.Attempts}, true
}

// Drain processes until the queue is empty and returns every delivery in
// order. It always terminates: each message is acked or dead-lettered
// within maxAttempts deliveries.
func (c *RetryingConsumer) Drain() []Delivery {
	out := []Delivery{}
	for d, ok := c.ProcessNext(); ok; d, ok = c.ProcessNext() {
		out = append(out, d)
	}
	return out
}

// Acked returns the ids of successfully processed messages, in order.
func (c *RetryingConsumer) Acked() []string { return append([]string{}, c.acked...) }

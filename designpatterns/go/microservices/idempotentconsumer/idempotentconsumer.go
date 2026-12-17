// Package idempotentconsumer shows the Idempotent Consumer pattern.
//
// Brokers deliver at least once: a consumer that crashes before
// acknowledging, or an acknowledgement lost on the network, makes the broker
// send the same message again. The consumer therefore remembers the ids it
// has processed and skips a message whose id it already knows. Two details
// make or break it:
//
//  1. Same transaction. The id is recorded in the same transaction as the
//     side effect. Record it first and a failing effect is lost
//     (RecordFirstConsumer shows that bug); record it after, in a separate
//     step, and a crash in between processes the message twice.
//  2. Bounded memory. Ids are forgotten retentionMs after they were
//     processed (injected clock). The window must be longer than the
//     broker's longest redelivery delay, because a later duplicate is
//     processed again.
//
// (The outbox package has a minimal de-duplicating consumer; this one adds
// the transaction and the retention window.)
//
// Author: Animesh Kumar Dubey
package idempotentconsumer

import (
	"errors"
	"sync"
)

// ErrInvalidRetention is returned by New for a retention window <= 0.
var ErrInvalidRetention = errors.New("idempotentconsumer: retention must be positive")

// Message is a delivered message: an id chosen by the sender and a body.
type Message struct {
	MessageID string
	Body      string
}

// ConsumerTransaction stages a handler's writes; they become visible only
// when the consumer commits them.
type ConsumerTransaction struct {
	committed map[string]int
	writes    map[string]int
}

func newTransaction(committed map[string]int) *ConsumerTransaction {
	return &ConsumerTransaction{committed: committed, writes: make(map[string]int)}
}

// Get returns the value of key as this transaction sees it (0 if absent).
func (tx *ConsumerTransaction) Get(key string) int {
	if v, ok := tx.writes[key]; ok {
		return v
	}
	return tx.committed[key]
}

// Put stages key = value.
func (tx *ConsumerTransaction) Put(key string, value int) { tx.writes[key] = value }

func (tx *ConsumerTransaction) commit() {
	for k, v := range tx.writes {
		tx.committed[k] = v
	}
}

// Handler performs the side effect through tx; return an error to fail.
type Handler func(m Message, tx *ConsumerTransaction) error

// processedID is one remembered id with the time it was processed.
type processedID struct {
	id string
	at int64
}

// IdempotentMessageConsumer runs its handler at most once per message id
// within the retention window. It is safe for concurrent use; the lock is
// held while handling so two deliveries of one id cannot both run.
type IdempotentMessageConsumer struct {
	mu          sync.Mutex
	handler     Handler
	clock       func() int64
	retentionMs int64
	state       map[string]int // the consumer's own data (e.g. balances)
	// Remembered ids in processing order. Times only grow, so the oldest
	// entries are at the front and expiry stops at the first fresh one.
	order      []processedID
	processed  map[string]int64
	duplicates int
}

// New returns a consumer with an empty state. clock returns the current
// time in milliseconds. It fails with ErrInvalidRetention if retentionMs <= 0.
func New(handler Handler, clock func() int64, retentionMs int64) (*IdempotentMessageConsumer, error) {
	if retentionMs <= 0 {
		return nil, ErrInvalidRetention
	}
	return &IdempotentMessageConsumer{
		handler: handler, clock: clock, retentionMs: retentionMs,
		state: make(map[string]int), processed: make(map[string]int64),
	}, nil
}

// Handle processes m unless its id was seen and reports whether it ran. If
// the handler fails, none of its writes are kept, the id is not recorded and
// the error is returned, so a redelivery tries again.
func (c *IdempotentMessageConsumer) Handle(m Message) (bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.forgetExpired()
	if _, ok := c.processed[m.MessageID]; ok {
		c.duplicates++
		return false, nil
	}
	tx := newTransaction(c.state)
	if err := c.handler(m, tx); err != nil {
		return false, err // rollback = drop the staged writes
	}
	// Commit: the effect and the id in one step. A real service does this in
	// one database transaction (a processed_messages table next to its data).
	tx.commit()
	now := c.clock()
	c.processed[m.MessageID] = now
	c.order = append(c.order, processedID{m.MessageID, now})
	return true, nil
}

// Value returns the committed value of key (0 if absent).
func (c *IdempotentMessageConsumer) Value(key string) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.state[key]
}

// Remembered returns how many ids are remembered after forgetting expired ones.
func (c *IdempotentMessageConsumer) Remembered() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.forgetExpired()
	return len(c.processed)
}

// Duplicates returns how many duplicate deliveries were skipped.
func (c *IdempotentMessageConsumer) Duplicates() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.duplicates
}

// forgetExpired drops ids that are retentionMs or more old (exactly
// retentionMs old is forgotten). Caller holds the lock.
func (c *IdempotentMessageConsumer) forgetExpired() {
	now := c.clock()
	i := 0
	for ; i < len(c.order) && now-c.order[i].at >= c.retentionMs; i++ {
		delete(c.processed, c.order[i].id)
	}
	c.order = c.order[i:]
}

// RecordFirstConsumer records the id BEFORE the side effect. DO NOT COPY: if
// the handler fails after the id was recorded, the redelivery is skipped and
// the effect is lost for good. Kept so the tests can show the bug.
type RecordFirstConsumer struct {
	handler   Handler
	state     map[string]int
	processed map[string]bool
}

// NewRecordFirstConsumer wraps handler.
func NewRecordFirstConsumer(handler Handler) *RecordFirstConsumer {
	return &RecordFirstConsumer{handler: handler, state: make(map[string]int), processed: make(map[string]bool)}
}

// Handle records the id, then runs the handler (the wrong order).
func (c *RecordFirstConsumer) Handle(m Message) (bool, error) {
	if c.processed[m.MessageID] {
		return false, nil
	}
	c.processed[m.MessageID] = true // BUG: recorded before the effect succeeded
	tx := newTransaction(c.state)
	if err := c.handler(m, tx); err != nil {
		return false, err
	}
	tx.commit()
	return true, nil
}

// Value returns the committed value of key (0 if absent).
func (c *RecordFirstConsumer) Value(key string) int { return c.state[key] }

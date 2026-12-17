// Package outbox shows the Transactional Outbox pattern.
//
// The problem: a service must save an order AND tell other services about
// it. Writing to the database and then publishing to a broker is two
// separate systems; a crash between them either loses the event (saved, not
// published) or announces an order that does not exist (published, rolled
// back).
//
// The fix has three parts, all in this package:
//
//  1. Store: the order row and an "outbox" row describing the event are
//     written in ONE local transaction (Store.WithTx). Both commit or
//     neither does.
//  2. Relay: a separate loop reads pending outbox rows in insertion order,
//     publishes each, and only then marks it sent. If publishing fails, the
//     row stays pending and the next run tries again.
//  3. IdempotentConsumer: because a crash can happen after publishing but
//     before marking sent, delivery is "at least once". Consumers therefore
//     remember event ids and ignore duplicates, which turns at-least-once
//     delivery into effectively-once processing.
//
// Everything is in memory and deterministic (event ids are "evt-1", ...).
//
// Author: Animesh Kumar Dubey
package outbox

import (
	"encoding/json"
	"errors"
	"fmt"
	"sync"
)

// Sentinel errors.
var (
	ErrDuplicateOrder = errors.New("outbox: duplicate order id")
	ErrInvalidOrder   = errors.New("outbox: invalid order")
	ErrUnknownEvent   = errors.New("outbox: unknown event id")
)

// OrderCreated is the event type written when an order is saved.
const OrderCreated = "order.created"

// Order is the business record.
type Order struct {
	ID         string `json:"order_id"`
	Customer   string `json:"customer"`
	TotalCents int    `json:"total_cents"`
}

// Event is an outbox row as published to the outside world.
type Event struct {
	ID          string `json:"id"`
	Type        string `json:"type"`
	AggregateID string `json:"aggregate_id"`
	Payload     string `json:"payload"`
}

// Encode serialises the event as JSON (what a broker would carry).
func (e Event) Encode() string {
	b, _ := json.Marshal(e) // cannot fail: only string fields
	return string(b)
}

// DecodeEvent parses the output of Event.Encode.
func DecodeEvent(s string) (Event, error) {
	var e Event
	if err := json.Unmarshal([]byte(s), &e); err != nil {
		return Event{}, fmt.Errorf("outbox: decode event: %w", err)
	}
	return e, nil
}

type outboxRow struct {
	event Event
	sent  bool
}

// Store is an in-memory database with two tables: orders and outbox.
// It is safe for concurrent use.
type Store struct {
	mu        sync.Mutex
	orders    map[string]Order
	outbox    []outboxRow // insertion order == publication order
	nextEvent int
	// fault, when set, is called before each staged write with the table
	// name ("orders" or "outbox"); a non-nil error aborts the transaction.
	// It simulates a disk or constraint failure in tests.
	fault func(table string) error
}

// NewStore returns an empty store.
func NewStore() *Store {
	return &Store{orders: make(map[string]Order)}
}

// InjectFault installs (or with nil removes) a write-failure hook.
func (s *Store) InjectFault(f func(table string) error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.fault = f
}

// Tx stages writes; nothing is visible until the transaction commits.
type Tx struct {
	store  *Store
	orders []Order
	events []Event // ids are assigned at commit
}

// InsertOrder stages an order row.
func (tx *Tx) InsertOrder(o Order) error {
	if o.ID == "" || o.TotalCents < 0 {
		return fmt.Errorf("%w: %+v", ErrInvalidOrder, o)
	}
	if _, exists := tx.store.orders[o.ID]; exists {
		return fmt.Errorf("%w: %q", ErrDuplicateOrder, o.ID)
	}
	for _, staged := range tx.orders {
		if staged.ID == o.ID {
			return fmt.Errorf("%w: %q", ErrDuplicateOrder, o.ID)
		}
	}
	if err := tx.store.checkFault("orders"); err != nil {
		return err
	}
	tx.orders = append(tx.orders, o)
	return nil
}

// AppendEvent stages an outbox row.
func (tx *Tx) AppendEvent(eventType, aggregateID, payload string) error {
	if err := tx.store.checkFault("outbox"); err != nil {
		return err
	}
	tx.events = append(tx.events, Event{Type: eventType, AggregateID: aggregateID, Payload: payload})
	return nil
}

func (s *Store) checkFault(table string) error {
	if s.fault != nil {
		if err := s.fault(table); err != nil {
			return fmt.Errorf("write %s: %w", table, err)
		}
	}
	return nil
}

// WithTx runs fn in a transaction: if fn returns nil every staged write is
// applied at once, otherwise none is. The store lock is held for the whole
// transaction (serializable isolation, the simplest correct choice), so fn
// must use only tx and must not call other Store methods.
func (s *Store) WithTx(fn func(tx *Tx) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	tx := &Tx{store: s}
	if err := fn(tx); err != nil {
		return err // rollback = simply drop the staged writes
	}
	for _, o := range tx.orders {
		s.orders[o.ID] = o
	}
	for _, e := range tx.events {
		s.nextEvent++
		e.ID = fmt.Sprintf("evt-%d", s.nextEvent)
		s.outbox = append(s.outbox, outboxRow{event: e})
	}
	return nil
}

// PlaceOrder saves o and its OrderCreated event atomically.
func (s *Store) PlaceOrder(o Order) error {
	payload, _ := json.Marshal(o) // cannot fail: plain struct
	return s.WithTx(func(tx *Tx) error {
		if err := tx.InsertOrder(o); err != nil {
			return err
		}
		return tx.AppendEvent(OrderCreated, o.ID, string(payload))
	})
}

// Order looks up a committed order.
func (s *Store) Order(id string) (Order, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	o, ok := s.orders[id]
	return o, ok
}

// OrderCount returns the number of committed orders.
func (s *Store) OrderCount() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.orders)
}

// Pending returns unsent events, oldest first. Cost: O(outbox size); a real
// table would have an index on (sent, id).
func (s *Store) Pending() []Event {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []Event
	for _, r := range s.outbox {
		if !r.sent {
			out = append(out, r.event)
		}
	}
	return out
}

// MarkSent flags an event as published. Marking twice is harmless.
func (s *Store) MarkSent(eventID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.outbox {
		if s.outbox[i].event.ID == eventID {
			s.outbox[i].sent = true
			return nil
		}
	}
	return fmt.Errorf("%w: %q", ErrUnknownEvent, eventID)
}

// Publisher sends an event to the outside world (a broker, a bus...).
type Publisher interface {
	Publish(Event) error
}

// PublisherFunc adapts a function to Publisher.
type PublisherFunc func(Event) error

// Publish calls f.
func (f PublisherFunc) Publish(e Event) error { return f(e) }

// Relay moves events from the outbox to a Publisher.
type Relay struct {
	store *Store
	pub   Publisher
}

// NewRelay returns a relay from store to pub.
func NewRelay(store *Store, pub Publisher) *Relay {
	return &Relay{store: store, pub: pub}
}

// RunOnce publishes pending events in order and returns how many it marked
// sent. It stops at the first publish failure and returns that error: going
// on would publish later events before an earlier one, breaking the order
// consumers rely on. The failed event stays pending for the next run.
func (r *Relay) RunOnce() (int, error) {
	sent := 0
	for _, e := range r.store.Pending() {
		if err := r.pub.Publish(e); err != nil {
			return sent, fmt.Errorf("relay: publish %s: %w", e.ID, err)
		}
		// A crash right here would leave e pending although it was
		// delivered; the next run re-publishes it. That is why consumers
		// must be idempotent.
		if err := r.store.MarkSent(e.ID); err != nil {
			return sent, err
		}
		sent++
	}
	return sent, nil
}

// IdempotentConsumer processes each event id at most once.
// It is safe for concurrent use.
type IdempotentConsumer struct {
	mu     sync.Mutex
	seen   map[string]bool
	handle func(Event) error
}

// NewIdempotentConsumer wraps handle with de-duplication by event id.
func NewIdempotentConsumer(handle func(Event) error) *IdempotentConsumer {
	return &IdempotentConsumer{seen: make(map[string]bool), handle: handle}
}

// Consume runs the handler for an unseen event and returns true, or returns
// false for a duplicate. If the handler fails the id is NOT remembered, so a
// redelivery gets another chance. The lock is held while handling so two
// concurrent deliveries of the same id cannot both run the handler.
func (c *IdempotentConsumer) Consume(e Event) (bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.seen[e.ID] {
		return false, nil
	}
	if err := c.handle(e); err != nil {
		return false, err
	}
	c.seen[e.ID] = true
	return true, nil
}

// Processed returns how many distinct events were handled successfully.
func (c *IdempotentConsumer) Processed() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.seen)
}

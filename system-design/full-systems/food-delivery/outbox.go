// Transactional outbox: every order state change appends an event to the
// city's outbox in the same critical section (the same database
// transaction in production) as the change itself, so an event exists if
// and only if the change happened. A relay publishes pending events to the
// consumers (push notifications, the menu cache invalidator, analytics)
// and then marks them published. If the relay crashes between the two, the
// events are published again: delivery is at least once, so every consumer
// keeps an inbox of event ids and drops duplicates.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"fmt"
	"sync"
	"time"
)

// Event is one outbox row.
type Event struct {
	ID      string            `json:"id"`
	Seq     int               `json:"seq"`
	OrderID string            `json:"order_id,omitempty"`
	Type    string            `json:"type"`
	At      time.Time         `json:"at"`
	Data    map[string]string `json:"data,omitempty"`
}

// Outbox is an append-only list of events with a published watermark.
type Outbox struct {
	mu        sync.Mutex
	prefix    string
	events    []Event
	published int // events[:published] are published
	trimmed   int // events dropped from the front after publishing
}

// NewOutbox creates an outbox whose event ids start with prefix.
func NewOutbox(prefix string) *Outbox { return &Outbox{prefix: prefix} }

// Append adds an event (called under the engine lock, with the change).
func (o *Outbox) Append(orderID, typ string, at time.Time, data map[string]string) Event {
	o.mu.Lock()
	defer o.mu.Unlock()
	seq := o.trimmed + len(o.events) + 1
	e := Event{ID: fmt.Sprintf("%s-e%07d", o.prefix, seq), Seq: seq, OrderID: orderID, Type: typ, At: at, Data: data}
	o.events = append(o.events, e)
	return e
}

// Pending returns up to n unpublished events, oldest first.
func (o *Outbox) Pending(n int) []Event {
	o.mu.Lock()
	defer o.mu.Unlock()
	rest := o.events[o.published:]
	if n > 0 && len(rest) > n {
		rest = rest[:n]
	}
	return append([]Event(nil), rest...)
}

// MarkPublished moves the watermark past seq and trims published events
// beyond a small tail (production: a cleanup job deletes old rows).
func (o *Outbox) MarkPublished(seq int) {
	o.mu.Lock()
	defer o.mu.Unlock()
	idx := seq - o.trimmed
	if idx > o.published && idx <= len(o.events) {
		o.published = idx
	}
	if o.published > 4096 {
		drop := o.published - 1024
		o.events = append([]Event(nil), o.events[drop:]...)
		o.published -= drop
		o.trimmed += drop
	}
}

// Backlog returns the number of unpublished events.
func (o *Outbox) Backlog() int {
	o.mu.Lock()
	defer o.mu.Unlock()
	return len(o.events) - o.published
}

// Total returns every event ever appended.
func (o *Outbox) Total() int {
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.trimmed + len(o.events)
}

// Consumer handles a published event.
type Consumer interface {
	Name() string
	Handle(e Event)
}

// Relay publishes outbox events to consumers. CrashAfterSend, when set,
// makes the next run publish a batch and "crash" before marking it, so the
// batch is published again on the following run.
type Relay struct {
	Consumers      []Consumer
	Batch          int
	CrashAfterSend bool
	Published      int
	Crashes        int
}

// Run publishes everything pending; it returns how many events were sent.
func (r *Relay) Run(o *Outbox) int {
	sent := 0
	for {
		batch := o.Pending(r.Batch)
		if len(batch) == 0 {
			return sent
		}
		for _, e := range batch {
			for _, c := range r.Consumers {
				c.Handle(e)
			}
			sent++
			r.Published++
		}
		if r.CrashAfterSend {
			r.CrashAfterSend = false
			r.Crashes++
			return sent
		}
		o.MarkPublished(batch[len(batch)-1].Seq)
	}
}

// Inbox remembers handled event ids (a bounded table in production with a
// TTL longer than the longest redelivery delay).
type Inbox struct {
	mu         sync.Mutex
	seen       map[string]bool
	Duplicates int
}

// NewInbox creates an empty inbox.
func NewInbox() *Inbox { return &Inbox{seen: map[string]bool{}} }

// First reports whether the event is new, and records it.
func (in *Inbox) First(id string) bool {
	in.mu.Lock()
	defer in.mu.Unlock()
	if in.seen[id] {
		in.Duplicates++
		return false
	}
	in.seen[id] = true
	return true
}

// Notifier is the push-notification consumer: one message per order event,
// never two for the same event.
type Notifier struct {
	Inbox *Inbox
	mu    sync.Mutex
	Sent  map[string]int // order id -> notifications sent
	Total int
}

// NewNotifier creates the notification consumer.
func NewNotifier() *Notifier { return &Notifier{Inbox: NewInbox(), Sent: map[string]int{}} }

// Name implements Consumer.
func (n *Notifier) Name() string { return "notifications" }

// Handle sends one push per new event.
func (n *Notifier) Handle(e Event) {
	if e.OrderID == "" || !n.Inbox.First(e.ID) {
		return
	}
	n.mu.Lock()
	n.Sent[e.OrderID]++
	n.Total++
	n.mu.Unlock()
}

// CacheInvalidator drops a restaurant's cached menu when one of its limited
// items sells out (or comes back), so pages stop offering it.
type CacheInvalidator struct {
	Cache *MenuCache
	Inbox *Inbox
}

// Name implements Consumer.
func (c *CacheInvalidator) Name() string { return "menu-cache-invalidator" }

// Handle invalidates on item events.
func (c *CacheInvalidator) Handle(e Event) {
	if (e.Type != "item.sold_out" && e.Type != "item.available") || !c.Inbox.First(e.ID) {
		return
	}
	c.Cache.Invalidate(e.Data["restaurant_id"])
}

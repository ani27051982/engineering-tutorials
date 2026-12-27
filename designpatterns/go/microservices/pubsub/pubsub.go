// Package pubsub shows Publish-Subscribe through a broker: asynchronous,
// buffered fan-out between services.
//
// Compare with the in-process observer (behavioral/observer): there, Publish
// calls every subscriber synchronously, a slow subscriber slows the
// publisher, and a subscriber that is down misses the event. Here the broker
// sits in between:
//
//   - each subscription has a pattern and its own queue; Publish copies the
//     message into every matching queue (fan-out) and returns at once;
//   - consumers pull with Poll and acknowledge with Ack;
//   - a polled message is invisible for the visibility timeout; if it is not
//     acknowledged by then it is delivered again with Attempt one higher.
//     Delivery is at least once, so consumers must be idempotent.
//
// Patterns are dot-separated; "*" matches exactly one segment ("orders.*"
// matches "orders.created", not "orders.created.eu"). Behaviour matches
// fixtures/regression/pubsub.json.
//
// Author: Animesh Kumar Dubey
package pubsub

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"
)

// Sentinel errors; wrapped with %w, so test them with errors.Is.
var (
	ErrInvalidTopic          = errors.New("pubsub: invalid topic or pattern")
	ErrUnknownSubscription   = errors.New("pubsub: unknown subscription")
	ErrDuplicateSubscription = errors.New("pubsub: subscription already exists")
	ErrInvalidArgument       = errors.New("pubsub: invalid argument")
)

// Message is a delivered message. Attempt is 1 on the first delivery, 2 on
// the first redelivery, ...
type Message struct {
	ID      string `json:"id"`
	Topic   string `json:"topic"`
	Payload string `json:"payload"`
	Attempt int    `json:"attempt"`
}

// entry is a message copy inside one subscription's queue.
type entry struct {
	id, topic, payload string
	attempts           int
	visibleAt          time.Time // zero value: visible now
}

type subscription struct {
	pattern string
	queue   []*entry
}

// Broker is an in-memory broker with topics, subscriptions, pull, ack and
// redelivery. It is safe for concurrent use.
type Broker struct {
	mu            sync.Mutex
	timeout       time.Duration
	now           func() time.Time
	subscriptions map[string]*subscription
	nextID        int
}

// NewBroker returns an empty broker. The visibility timeout must be at least
// 1 ms.
func NewBroker(visibilityTimeout time.Duration, now func() time.Time) (*Broker, error) {
	if visibilityTimeout < time.Millisecond || now == nil {
		return nil, fmt.Errorf("%w: visibility timeout must be >= 1ms and a clock is required", ErrInvalidArgument)
	}
	return &Broker{timeout: visibilityTimeout, now: now, subscriptions: make(map[string]*subscription)}, nil
}

// TopicMatches reports whether pattern matches topic: "*" matches exactly
// one segment, every other segment must be equal. Comparing segment counts
// first stops "orders.*" matching "orders" or "orders.created.eu".
func TopicMatches(pattern, topic string) bool {
	p, t := strings.Split(pattern, "."), strings.Split(topic, ".")
	if len(p) != len(t) {
		return false
	}
	for i := range p {
		if p[i] != "*" && p[i] != t[i] {
			return false
		}
	}
	return true
}

func validate(name string, allowWildcard bool) error {
	for _, segment := range strings.Split(name, ".") {
		if segment == "" {
			return fmt.Errorf("%w: empty segment in %q", ErrInvalidTopic, name)
		}
		// "orders.cr*" is rejected rather than read as a prefix match.
		if strings.Contains(segment, "*") && (!allowWildcard || segment != "*") {
			return fmt.Errorf("%w: invalid wildcard in %q", ErrInvalidTopic, name)
		}
	}
	return nil
}

// Subscribe creates a subscription; only messages published from now on
// reach it.
func (b *Broker) Subscribe(name, pattern string) error {
	if strings.TrimSpace(name) == "" {
		return fmt.Errorf("%w: blank subscription name", ErrInvalidArgument)
	}
	if err := validate(pattern, true); err != nil {
		return err
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if _, ok := b.subscriptions[name]; ok {
		return fmt.Errorf("%w: %q", ErrDuplicateSubscription, name)
	}
	b.subscriptions[name] = &subscription{pattern: pattern}
	return nil
}

// Unsubscribe deletes a subscription and its queue; false if it did not
// exist.
func (b *Broker) Unsubscribe(name string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	_, ok := b.subscriptions[name]
	delete(b.subscriptions, name)
	return ok
}

// Publish copies the message into every matching queue and returns its id
// ("m1", "m2", ...). With no match it is dropped: this broker keeps no
// history for late subscribers.
func (b *Broker) Publish(topic, payload string) (string, error) {
	if err := validate(topic, false); err != nil {
		return "", err
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.nextID++
	id := fmt.Sprintf("m%d", b.nextID)
	// Map order does not matter here: each queue is independent.
	for _, sub := range b.subscriptions {
		if TopicMatches(sub.pattern, topic) {
			// A separate entry per queue: an ack in one subscription must not
			// touch another's copy.
			sub.queue = append(sub.queue, &entry{id: id, topic: topic, payload: payload})
		}
	}
	return id, nil
}

func (b *Broker) get(name string) (*subscription, error) {
	sub, ok := b.subscriptions[name]
	if !ok {
		return nil, fmt.Errorf("%w: %q", ErrUnknownSubscription, name)
	}
	return sub, nil
}

// Poll receives up to max visible messages, oldest first. Each becomes
// invisible for the visibility timeout. A message whose timeout has passed
// (at exactly the timeout, too) is visible again and, being older, comes
// before newer ones. The result is non-nil.
func (b *Broker) Poll(name string, max int) ([]Message, error) {
	if max < 1 {
		return nil, fmt.Errorf("%w: max must be >= 1", ErrInvalidArgument)
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	sub, err := b.get(name)
	if err != nil {
		return nil, err
	}
	now := b.now()
	out := []Message{}
	for _, e := range sub.queue {
		if len(out) == max {
			break
		}
		if !e.visibleAt.After(now) {
			e.attempts++
			e.visibleAt = now.Add(b.timeout)
			out = append(out, Message{e.id, e.topic, e.payload, e.attempts})
		}
	}
	return out, nil
}

// Ack confirms processing; the message leaves the queue for good. It returns
// false for an unknown, already acknowledged or never delivered message.
func (b *Broker) Ack(name, messageID string) (bool, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	sub, err := b.get(name)
	if err != nil {
		return false, err
	}
	for i, e := range sub.queue {
		if e.id == messageID && e.attempts >= 1 {
			sub.queue = append(sub.queue[:i], sub.queue[i+1:]...)
			return true, nil
		}
	}
	return false, nil
}

// PendingCount returns the messages still queued, waiting or in flight.
func (b *Broker) PendingCount(name string) (int, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	sub, err := b.get(name)
	if err != nil {
		return 0, err
	}
	return len(sub.queue), nil
}

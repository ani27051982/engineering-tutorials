// Package observer shows the Observer (publish/subscribe) pattern with an
// in-process EventBus. Publishers know only a topic name, never who listens;
// subscribers register interest per topic and are notified synchronously, in
// the order they subscribed. Behaviour matches fixtures/regression/observer.json.
//
// Author: Animesh Kumar Dubey
package observer

import "sync"

// Subscriber receives messages for the topics it subscribed to.
// Name identifies the subscriber: the bus treats two subscribers with the
// same name as the same subscriber (that is how duplicates are detected).
type Subscriber interface {
	Name() string
	Notify(topic, message string)
}

// funcSubscriber adapts a plain function to the Subscriber interface.
type funcSubscriber struct {
	name string
	fn   func(topic, message string)
}

func (s funcSubscriber) Name() string { return s.name }

func (s funcSubscriber) Notify(topic, message string) {
	if s.fn != nil {
		s.fn(topic, message)
	}
}

// NewSubscriber returns a Subscriber called name that runs fn on every
// message. A nil fn gives a subscriber that ignores messages.
func NewSubscriber(name string, fn func(topic, message string)) Subscriber {
	return funcSubscriber{name: name, fn: fn}
}

// EventBus routes published messages to the subscribers of a topic.
// It is safe for concurrent use.
type EventBus struct {
	mu sync.Mutex
	// subs keeps a slice per topic, not a map, because delivery order must
	// follow subscription order and Go map iteration order is random.
	subs map[string][]Subscriber
}

// NewEventBus returns an empty bus.
func NewEventBus() *EventBus {
	return &EventBus{subs: make(map[string][]Subscriber)}
}

// Subscribe registers s for topic. It returns false (and changes nothing)
// when a subscriber with the same name is already registered for topic, so
// nobody receives a message twice. Cost: O(subscribers of topic).
func (b *EventBus) Subscribe(s Subscriber, topic string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, existing := range b.subs[topic] {
		if existing.Name() == s.Name() {
			return false
		}
	}
	b.subs[topic] = append(b.subs[topic], s)
	return true
}

// Unsubscribe removes the subscriber called name from topic. It returns
// false when there was nothing to remove (not an error: unsubscribing twice
// is harmless). The remaining subscribers keep their relative order.
func (b *EventBus) Unsubscribe(name, topic string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	list := b.subs[topic]
	for i, s := range list {
		if s.Name() == name {
			// Build a new slice instead of shifting in place: a Publish
			// running concurrently may still be iterating its snapshot of
			// the old backing array.
			next := make([]Subscriber, 0, len(list)-1)
			next = append(next, list[:i]...)
			next = append(next, list[i+1:]...)
			if len(next) == 0 {
				delete(b.subs, topic)
			} else {
				b.subs[topic] = next
			}
			return true
		}
	}
	return false
}

// Publish delivers message to every subscriber of topic, in subscription
// order, and returns how many were notified.
//
// The subscriber list is copied under the lock and the callbacks run after
// the lock is released. A subscriber may therefore subscribe, unsubscribe or
// publish from inside Notify without deadlocking; such changes take effect
// from the next Publish.
func (b *EventBus) Publish(topic, message string) int {
	b.mu.Lock()
	snapshot := append([]Subscriber(nil), b.subs[topic]...)
	b.mu.Unlock()
	for _, s := range snapshot {
		s.Notify(topic, message)
	}
	return len(snapshot)
}

// SubscriberCount returns how many subscribers topic has.
func (b *EventBus) SubscriberCount(topic string) int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return len(b.subs[topic])
}

//go:build integration

// Integration tests: outbox observer.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/observer"
	"tutorials/designpatterns/microservices/outbox"
)

// TestOutboxRelayBusIdempotentConsumer runs outbox relay -> EventBus ->
// idempotent consumer and checks that every order is handled exactly once
// even though (a) one publish "fails" after the bus already delivered it
// (a lost acknowledgement, so the relay re-publishes) and (b) the relay runs
// more times than needed.
func TestOutboxRelayBusIdempotentConsumer(t *testing.T) {
	store := outbox.NewStore()
	bus := observer.NewEventBus()

	var handled []string
	consumer := outbox.NewIdempotentConsumer(func(e outbox.Event) error {
		handled = append(handled, e.AggregateID)
		return nil
	})
	var decodeErrs []error
	duplicates := 0
	bus.Subscribe(observer.NewSubscriber("shipping-service", func(_, msg string) {
		e, err := outbox.DecodeEvent(msg)
		if err != nil {
			decodeErrs = append(decodeErrs, err)
			return
		}
		if fresh, _ := consumer.Consume(e); !fresh {
			duplicates++
		}
	}), outbox.OrderCreated)

	// The publisher delivers to the bus, but for evt-2 the first ack is lost.
	lostAck := map[string]bool{"evt-2": true}
	relay := outbox.NewRelay(store, outbox.PublisherFunc(func(e outbox.Event) error {
		bus.Publish(e.Type, e.Encode())
		if lostAck[e.ID] {
			delete(lostAck, e.ID)
			return errors.New("broker ack timeout")
		}
		return nil
	}))

	for _, id := range []string{"o1", "o2", "o3"} {
		if err := store.PlaceOrder(outbox.Order{ID: id, Customer: "c", TotalCents: 100}); err != nil {
			t.Fatal(err)
		}
	}

	if n, err := relay.RunOnce(); n != 1 || err == nil {
		t.Fatalf("run 1: n = %d, err = %v", n, err)
	}
	if n, err := relay.RunOnce(); n != 2 || err != nil {
		t.Fatalf("run 2: n = %d, err = %v", n, err)
	}
	if n, err := relay.RunOnce(); n != 0 || err != nil {
		t.Fatalf("run 3 (nothing pending): n = %d, err = %v", n, err)
	}

	if len(decodeErrs) > 0 {
		t.Fatal(decodeErrs)
	}
	if !reflect.DeepEqual(handled, []string{"o1", "o2", "o3"}) {
		t.Fatalf("handled = %v", handled)
	}
	if duplicates != 1 || consumer.Processed() != 3 {
		t.Fatalf("duplicates = %d, processed = %d", duplicates, consumer.Processed())
	}
}

// A failed write must not reach the bus at all: no row, no event.
func TestRolledBackOrderIsNeverPublished(t *testing.T) {
	store := outbox.NewStore()
	bus := observer.NewEventBus()
	delivered := 0
	bus.Subscribe(observer.NewSubscriber("audit", func(string, string) { delivered++ }), outbox.OrderCreated)
	relay := outbox.NewRelay(store, outbox.PublisherFunc(func(e outbox.Event) error {
		bus.Publish(e.Type, e.Encode())
		return nil
	}))

	store.InjectFault(func(table string) error {
		if table == "outbox" {
			return errors.New("disk full")
		}
		return nil
	})
	if err := store.PlaceOrder(outbox.Order{ID: "o1"}); err == nil {
		t.Fatal("expected write failure")
	}
	relay.RunOnce()
	if delivered != 0 || store.OrderCount() != 0 {
		t.Fatalf("delivered = %d, orders = %d", delivered, store.OrderCount())
	}
}

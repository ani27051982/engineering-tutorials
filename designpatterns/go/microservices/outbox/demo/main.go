// Command demo runs the Transactional Outbox lesson and prints each step.
//
// PlaceOrder writes the order row and its "order.created" event in one
// transaction, so either both exist or neither does. A Relay later publishes
// pending events and marks them sent; if the ack is lost the event is sent
// again, so the consumer is idempotent. The demo also injects a write fault
// to show the rollback, and the duplicate-order error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/outbox/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	"tutorials/designpatterns/microservices/outbox"
)

func main() {
	fmt.Println("== Outbox ==")
	store := outbox.NewStore()
	_ = store.PlaceOrder(outbox.Order{ID: "o-1", Customer: "ada", TotalCents: 2500})
	_ = store.PlaceOrder(outbox.Order{ID: "o-2", Customer: "bob", TotalCents: 990})
	fmt.Printf("PlaceOrder x2 -> orders %d, pending events %d\n", store.OrderCount(), len(store.Pending()))
	fmt.Printf("pending[0] -> %s\n", store.Pending()[0].Encode())

	// Atomicity: the outbox write fails, so the order row is not kept either.
	store.InjectFault(func(table string) error {
		if table == "outbox" {
			return errors.New("disk full")
		}
		return nil
	})
	err := store.PlaceOrder(outbox.Order{ID: "o-3", Customer: "cy", TotalCents: 100})
	_, saved := store.Order("o-3")
	fmt.Printf("PlaceOrder(o-3) with outbox fault -> error: %v; order saved %v\n", err, saved)
	store.InjectFault(nil)

	var handled []string
	consumer := outbox.NewIdempotentConsumer(func(e outbox.Event) error {
		handled = append(handled, e.AggregateID)
		return nil
	})
	var published []outbox.Event
	// First run: the broker loses the second ack, so the relay stops there.
	lossy := outbox.PublisherFunc(func(e outbox.Event) error {
		published = append(published, e)
		_, _ = consumer.Consume(e) // the consumer did get it...
		if e.ID == "evt-2" && len(published) == 2 {
			return errors.New("ack lost") // ...but the relay never hears back
		}
		return nil
	})
	sent, err := outbox.NewRelay(store, lossy).RunOnce()
	fmt.Printf("relay run 1 -> sent %d, error: %v; still pending %d\n", sent, err, len(store.Pending()))

	// Second run resends evt-2 (at-least-once); the consumer ignores the copy.
	sent, err = outbox.NewRelay(store, lossy).RunOnce()
	fmt.Printf("relay run 2 -> sent %d, err %v; pending %d\n", sent, err, len(store.Pending()))
	fmt.Printf("broker saw %d publishes; consumer handled %v once each (processed %d)\n",
		len(published), handled, consumer.Processed())

	// Edge case: a relay run with nothing pending is a no-op.
	sent, _ = outbox.NewRelay(store, lossy).RunOnce()
	fmt.Printf("relay run 3 -> sent %d\n", sent)

	if err := store.PlaceOrder(outbox.Order{ID: "o-1", Customer: "ada", TotalCents: 1}); err != nil {
		fmt.Printf("PlaceOrder(o-1 again) -> error: %v\n", err)
	}
	if err := store.MarkSent("evt-99"); err != nil {
		fmt.Printf("MarkSent(evt-99) -> error: %v\n", err)
	}
}

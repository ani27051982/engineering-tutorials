//go:build integration

// Integration tests: outbox dead letter queue.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"encoding/json"
	"errors"
	"reflect"
	"testing"

	dlq "tutorials/designpatterns/microservices/deadletterqueue"
	ic "tutorials/designpatterns/microservices/idempotentconsumer"
	"tutorials/designpatterns/microservices/outbox"
)

// TestOutboxDuplicatesChargedOnceAndPoisonDeadLettered runs transactional
// outbox -> work queue with a dead letter queue -> idempotent consumer. A
// lost broker acknowledgement makes the relay publish an event twice; the
// idempotent consumer charges it once. An order from a blocked customer is
// retried, then parked in the DLQ while the other orders keep flowing.
func TestOutboxDuplicatesChargedOnceAndPoisonDeadLettered(t *testing.T) {
	store := outbox.NewStore()
	for _, o := range []outbox.Order{{ID: "o1", Customer: "ann", TotalCents: 500}, {ID: "o2", Customer: "mallory", TotalCents: 900}, {ID: "o3", Customer: "ann", TotalCents: 250}} {
		if err := store.PlaceOrder(o); err != nil {
			t.Fatal(err)
		}
	}

	queue, dead := dlq.NewWorkQueue(), dlq.NewDeadLetterQueue()
	billing, _ := ic.New(func(m ic.Message, tx *ic.ConsumerTransaction) error {
		e, err := outbox.DecodeEvent(m.Body)
		if err != nil {
			return err
		}
		var o outbox.Order
		if err := json.Unmarshal([]byte(e.Payload), &o); err != nil {
			return err
		}
		if o.Customer == "mallory" {
			return errors.New("customer mallory is blocked")
		}
		tx.Put(o.Customer, tx.Get(o.Customer)+o.TotalCents)
		return nil
	}, func() int64 { return 0 }, 60000)
	consumer, _ := dlq.NewRetryingConsumer(queue, dead, func(m dlq.QueueMessage) error {
		_, err := billing.Handle(ic.Message{MessageID: m.MessageID, Body: m.Body})
		return err
	}, 3)

	// The broker receives evt-1 but the acknowledgement is lost: the relay
	// keeps it pending and publishes it again on the next run.
	loseAck := true
	relay := outbox.NewRelay(store, outbox.PublisherFunc(func(e outbox.Event) error {
		queue.Publish(e.ID, e.Encode())
		if loseAck {
			loseAck = false
			return errors.New("ack timeout")
		}
		return nil
	}))
	if n, err := relay.RunOnce(); n != 0 || err == nil {
		t.Fatalf("first run = %d, %v", n, err)
	}
	if n, err := relay.RunOnce(); n != 3 || err != nil {
		t.Fatalf("second run = %d, %v", n, err)
	}
	if queue.Depth() != 4 {
		t.Fatalf("depth = %d", queue.Depth())
	}

	var acked []string
	for _, d := range consumer.Drain() {
		if d.Outcome == dlq.Acked {
			acked = append(acked, d.MessageID)
		}
	}
	if !reflect.DeepEqual(acked, []string{"evt-1", "evt-1", "evt-3"}) {
		t.Fatalf("acked = %v", acked)
	}
	if billing.Value("ann") != 750 || billing.Duplicates() != 1 {
		t.Fatalf("ann = %d, duplicates = %d", billing.Value("ann"), billing.Duplicates())
	}
	letters := dead.Entries()
	if len(letters) != 1 || letters[0].MessageID != "evt-2" || letters[0].Attempts != 3 || letters[0].Reason != "customer mallory is blocked" {
		t.Fatalf("dead letters = %+v", letters)
	}
	if len(store.Pending()) != 0 {
		t.Fatal("events still pending")
	}
}

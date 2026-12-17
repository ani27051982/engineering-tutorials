// Unit tests for outbox.go in the outbox package.
//
// Author: Animesh Kumar Dubey

package outbox_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/outbox"
)

var errDisk = errors.New("disk full")

func eventIDs(es []outbox.Event) []string {
	ids := []string{}
	for _, e := range es {
		ids = append(ids, e.ID)
	}
	return ids
}

func TestOrderAndEventCommitTogether(t *testing.T) {
	s := outbox.NewStore()
	if err := s.PlaceOrder(outbox.Order{ID: "o1", Customer: "ada", TotalCents: 1500}); err != nil {
		t.Fatal(err)
	}
	if _, ok := s.Order("o1"); !ok {
		t.Fatal("order not saved")
	}
	p := s.Pending()
	if len(p) != 1 || p[0].ID != "evt-1" || p[0].Type != outbox.OrderCreated || p[0].AggregateID != "o1" {
		t.Fatalf("pending = %+v", p)
	}
	if p[0].Payload != `{"order_id":"o1","customer":"ada","total_cents":1500}` {
		t.Fatalf("payload = %s", p[0].Payload)
	}
}

func TestFailingOutboxWriteRollsBackOrder(t *testing.T) {
	s := outbox.NewStore()
	s.InjectFault(func(table string) error {
		if table == "outbox" {
			return errDisk
		}
		return nil
	})
	if err := s.PlaceOrder(outbox.Order{ID: "o1", TotalCents: 1}); !errors.Is(err, errDisk) {
		t.Fatalf("err = %v", err)
	}
	if s.OrderCount() != 0 || len(s.Pending()) != 0 {
		t.Fatal("partial write committed")
	}
	s.InjectFault(nil)
	if err := s.PlaceOrder(outbox.Order{ID: "o1", TotalCents: 1}); err != nil {
		t.Fatalf("retry after fault: %v", err)
	}
}

func TestDuplicateAndInvalidOrders(t *testing.T) {
	s := outbox.NewStore()
	s.PlaceOrder(outbox.Order{ID: "o1"})
	if err := s.PlaceOrder(outbox.Order{ID: "o1"}); !errors.Is(err, outbox.ErrDuplicateOrder) {
		t.Fatalf("dup: %v", err)
	}
	if err := s.PlaceOrder(outbox.Order{}); !errors.Is(err, outbox.ErrInvalidOrder) {
		t.Fatalf("invalid: %v", err)
	}
	if len(s.Pending()) != 1 {
		t.Fatal("rejected orders produced events")
	}
}

func TestRelayPublishesInOrderAndMarksSent(t *testing.T) {
	s := outbox.NewStore()
	for _, id := range []string{"o1", "o2", "o3"} {
		s.PlaceOrder(outbox.Order{ID: id})
	}
	var got []string
	relay := outbox.NewRelay(s, outbox.PublisherFunc(func(e outbox.Event) error {
		got = append(got, e.ID)
		return nil
	}))
	if n, err := relay.RunOnce(); n != 3 || err != nil {
		t.Fatalf("n = %d, err = %v", n, err)
	}
	if !reflect.DeepEqual(got, []string{"evt-1", "evt-2", "evt-3"}) {
		t.Fatalf("order = %v", got)
	}
	if n, _ := relay.RunOnce(); n != 0 || len(got) != 3 {
		t.Fatal("second run re-published sent events")
	}
}

func TestPublishFailureLeavesEventPending(t *testing.T) {
	s := outbox.NewStore()
	s.PlaceOrder(outbox.Order{ID: "o1"})
	s.PlaceOrder(outbox.Order{ID: "o2"})
	failures := 1
	var got []string
	relay := outbox.NewRelay(s, outbox.PublisherFunc(func(e outbox.Event) error {
		if e.ID == "evt-2" && failures > 0 {
			failures--
			return errors.New("broker down")
		}
		got = append(got, e.ID)
		return nil
	}))
	n, err := relay.RunOnce()
	if n != 1 || err == nil {
		t.Fatalf("n = %d, err = %v", n, err)
	}
	if ids := eventIDs(s.Pending()); !reflect.DeepEqual(ids, []string{"evt-2"}) {
		t.Fatalf("pending = %v", ids)
	}
	if n, err := relay.RunOnce(); n != 1 || err != nil {
		t.Fatalf("second run: n = %d, err = %v", n, err)
	}
	if !reflect.DeepEqual(got, []string{"evt-1", "evt-2"}) || len(s.Pending()) != 0 {
		t.Fatalf("got = %v", got)
	}
}

func TestIdempotentConsumer(t *testing.T) {
	handled := 0
	failNext := true
	c := outbox.NewIdempotentConsumer(func(outbox.Event) error {
		if failNext {
			failNext = false
			return errors.New("handler crashed")
		}
		handled++
		return nil
	})
	e := outbox.Event{ID: "evt-1"}
	if ok, err := c.Consume(e); ok || err == nil {
		t.Fatal("handler failure should surface")
	}
	if ok, err := c.Consume(e); !ok || err != nil {
		t.Fatalf("redelivery after failure: %v %v", ok, err)
	}
	if ok, _ := c.Consume(e); ok {
		t.Fatal("duplicate processed")
	}
	if handled != 1 || c.Processed() != 1 {
		t.Fatalf("handled = %d", handled)
	}
}

func TestEventEncodeRoundTrip(t *testing.T) {
	e := outbox.Event{ID: "evt-9", Type: "t", AggregateID: "a", Payload: `{"x":1}`}
	got, err := outbox.DecodeEvent(e.Encode())
	if err != nil || got != e {
		t.Fatalf("got %+v, %v", got, err)
	}
	if _, err := outbox.DecodeEvent("not json"); err == nil {
		t.Fatal("expected decode error")
	}
}

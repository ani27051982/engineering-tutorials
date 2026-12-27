// Unit tests for observer.go in the observer package.
//
// Author: Animesh Kumar Dubey

package observer_test

import (
	"fmt"
	"reflect"
	"sync"
	"testing"

	"tutorials/designpatterns/behavioral/observer"
)

// recorder collects deliveries as "name:message", the fixture format.
type recorder struct {
	mu  sync.Mutex
	log []string
}

func (r *recorder) sub(name string) observer.Subscriber {
	return observer.NewSubscriber(name, func(_, msg string) {
		r.mu.Lock()
		defer r.mu.Unlock()
		r.log = append(r.log, name+":"+msg)
	})
}

func TestDeliveryOrderFollowsSubscriptionOrder(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	bus.Subscribe(rec.sub("billing"), "order.created")
	bus.Subscribe(rec.sub("email"), "order.created")
	bus.Subscribe(rec.sub("audit"), "order.created")
	if n := bus.Publish("order.created", "o1"); n != 3 {
		t.Fatalf("delivered to %d", n)
	}
	want := []string{"billing:o1", "email:o1", "audit:o1"}
	if !reflect.DeepEqual(rec.log, want) {
		t.Fatalf("log = %v", rec.log)
	}
}

func TestDuplicateSubscribeIgnored(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	if !bus.Subscribe(rec.sub("a"), "t") {
		t.Fatal("first subscribe refused")
	}
	if bus.Subscribe(rec.sub("a"), "t") {
		t.Fatal("duplicate accepted")
	}
	bus.Publish("t", "m")
	if !reflect.DeepEqual(rec.log, []string{"a:m"}) {
		t.Fatalf("log = %v", rec.log)
	}
}

func TestUnsubscribeKeepsOrderOfOthers(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	for _, n := range []string{"a", "b", "c"} {
		bus.Subscribe(rec.sub(n), "t")
	}
	if !bus.Unsubscribe("b", "t") || bus.Unsubscribe("b", "t") {
		t.Fatal("unsubscribe should succeed once")
	}
	if bus.Unsubscribe("ghost", "t") {
		t.Fatal("unknown subscriber removed")
	}
	bus.Publish("t", "m")
	if !reflect.DeepEqual(rec.log, []string{"a:m", "c:m"}) {
		t.Fatalf("log = %v", rec.log)
	}
	if bus.SubscriberCount("t") != 2 {
		t.Fatalf("count = %d", bus.SubscriberCount("t"))
	}
}

func TestTopicsAreIsolated(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	bus.Subscribe(rec.sub("a"), "x")
	if n := bus.Publish("y", "m"); n != 0 || len(rec.log) != 0 {
		t.Fatalf("delivered %d: %v", n, rec.log)
	}
}

func TestSubscriberMayUnsubscribeItselfDuringPublish(t *testing.T) {
	bus := observer.NewEventBus()
	var got []string
	var once observer.Subscriber
	once = observer.NewSubscriber("once", func(topic, msg string) {
		got = append(got, msg)
		bus.Unsubscribe(once.Name(), topic) // would deadlock if Publish held the lock
	})
	bus.Subscribe(once, "t")
	bus.Publish("t", "first")
	bus.Publish("t", "second")
	if !reflect.DeepEqual(got, []string{"first"}) {
		t.Fatalf("got %v", got)
	}
}

func TestConcurrentPublish(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	bus.Subscribe(rec.sub("a"), "t")
	var wg sync.WaitGroup
	for range 50 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			bus.Publish("t", "m")
		}()
	}
	wg.Wait()
	if len(rec.log) != 50 {
		t.Fatalf("deliveries = %d", len(rec.log))
	}
}

func TestSubscribeAndUnsubscribeWhilePublishing(t *testing.T) {
	bus, rec := observer.NewEventBus(), &recorder{}
	var wg sync.WaitGroup
	for i := range 50 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			bus.Subscribe(rec.sub(fmt.Sprint(i)), "t")
			bus.Publish("t", "m")
			if i%2 == 0 {
				bus.Unsubscribe(fmt.Sprint(i), "t")
			}
		}()
	}
	wg.Wait()
	if n := bus.SubscriberCount("t"); n != 25 {
		t.Fatalf("%d subscribers left, want 25", n)
	}
}

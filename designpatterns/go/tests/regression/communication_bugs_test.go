//go:build regression

// Regression tests: communication bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regression tests for the microservices communication lessons. Each
// guards against a specific bug that is easy to reintroduce; the name says
// which one.

import (
	"errors"
	"math"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apicomposition"
	bff "tutorials/designpatterns/microservices/backendforfrontend"
	"tutorials/designpatterns/microservices/pubsub"
	"tutorials/designpatterns/microservices/servicediscovery"
)

// Bug: a stored round-robin index pointed past the end of the instance list
// once an instance expired (index out of range, or a dead instance chosen).
func TestRegressionRoundRobinIndexStaysInRangeAfterAnInstanceExpires(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	reg, _ := servicediscovery.NewRegistry(time.Second, clock.Now)
	for _, id := range []string{"a", "b", "c"} {
		if err := reg.Register("orders", id, "addr-"+id); err != nil {
			t.Fatal(err)
		}
	}
	client := servicediscovery.NewClient(reg)
	for range 2 {
		client.NextInstance("orders") // counter now 2, pointing at "c"
	}
	clock.t = clock.t.Add(600 * time.Millisecond)
	_ = reg.Heartbeat("orders", "a")
	clock.t = clock.t.Add(400 * time.Millisecond) // b and c expire
	for range 3 {
		in, err := client.NextInstance("orders")
		if err != nil || in.Address != "addr-a" {
			t.Fatalf("got %+v, %v; want addr-a", in, err)
		}
	}
}

// Bug: a heartbeat that arrived after the TTL quietly revived an instance
// that clients had already been told was gone.
func TestRegressionHeartbeatDoesNotReviveAnExpiredInstance(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	reg, _ := servicediscovery.NewRegistry(time.Second, clock.Now)
	_ = reg.Register("users", "u-1", "10.0.0.1:80")
	clock.t = clock.t.Add(time.Second)
	if err := reg.Heartbeat("users", "u-1"); !errors.Is(err, servicediscovery.ErrUnknownInstance) {
		t.Fatalf("late heartbeat: %v", err)
	}
	if _, err := reg.HealthyInstances("users"); !errors.Is(err, servicediscovery.ErrUnknownService) {
		t.Fatalf("instance should be gone: %v", err)
	}
}

// Bug: a sequential composer returned at the first failure, so later parts
// were never called; a parallel fan-out would have called them all.
func TestRegressionComposerCallsLaterPartsAfterAnEarlierPartFails(t *testing.T) {
	called := []string{}
	c := apicomposition.NewComposer()
	_ = c.AddPart("user", true, func() (any, error) { called = append(called, "user"); return nil, errors.New("down") })
	_ = c.AddPart("order", true, func() (any, error) { called = append(called, "order"); return "o", nil })
	_ = c.AddPart("recs", false, func() (any, error) { called = append(called, "recs"); return nil, errors.New("down") })
	_, err := c.Compose()
	var ce *apicomposition.CompositionError
	if !errors.As(err, &ce) || ce.Part != "user" {
		t.Fatalf("err = %v", err)
	}
	if len(called) != 3 {
		t.Fatalf("called %v, want all three parts", called)
	}
}

// Bug: computing "more pages follow" as len(items) == pageSize sent a
// NextPage when the last page was exactly full, so the app fetched an empty
// page.
func TestRegressionMobileNextPageIsNilWhenTheLastPageIsExactlyFull(t *testing.T) {
	catalog := bff.NewCatalog([]bff.Product{
		{ID: "p1", Name: "A", ImageURL: "i1"}, {ID: "p2", Name: "B", ImageURL: "i2"},
		{ID: "p3", Name: "C", ImageURL: "i3"}, {ID: "p4", Name: "D", ImageURL: "i4"},
	})
	m, _ := bff.NewMobileBFF(catalog, 2)
	page, err := m.ProductList(2)
	if err != nil || len(page.Items) != 2 || page.NextPage != nil {
		t.Fatalf("page 2 = %+v, %v", page, err)
	}
}

// Bug: all subscriptions shared one queue, so an ack by one consumer removed
// the message for the others.
func TestRegressionAckInOneSubscriptionDoesNotRemoveTheOtherCopy(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	b, _ := pubsub.NewBroker(time.Second, clock.Now)
	_ = b.Subscribe("billing", "orders.created")
	_ = b.Subscribe("email", "orders.created")
	id, _ := b.Publish("orders.created", "o-1")
	_, _ = b.Poll("billing", 1)
	if ok, _ := b.Ack("billing", id); !ok {
		t.Fatal("billing ack failed")
	}
	got, _ := b.Poll("email", 1)
	if len(got) != 1 || got[0].ID != id {
		t.Fatalf("email lost its copy: %+v", got)
	}
}

// Bug: matching "orders.*" as a string prefix also matched
// "orders.created.eu" (more segments) and "orders" (fewer).
func TestRegressionWildcardDoesNotMatchExtraSegments(t *testing.T) {
	if pubsub.TopicMatches("orders.*", "orders.created.eu") || pubsub.TopicMatches("orders.*", "orders") {
		t.Fatal("* must match exactly one segment")
	}
	if !pubsub.TopicMatches("orders.*", "orders.created") {
		t.Fatal("orders.* must match orders.created")
	}
}

// Bug: (page-1)*pageSize wrapped around for a huge page number, so the web
// BFF answered page 1 again and the mobile BFF panicked on a negative offset.
func TestRegressionHugePageNumberDoesNotWrapAround(t *testing.T) {
	catalog := bff.NewCatalog([]bff.Product{{ID: "p1"}, {ID: "p2"}})
	web, err := bff.NewWebBFF(catalog, 4, 0)
	if err != nil {
		t.Fatal(err)
	}
	page, err := web.ProductList(math.MaxInt/4 + 2)
	if err != nil || len(page.Items) != 0 {
		t.Fatalf("web page = %+v, %v; want an empty page", page, err)
	}
	mobile, err := bff.NewMobileBFF(catalog, 2)
	if err != nil {
		t.Fatal(err)
	}
	last, err := mobile.ProductList(math.MaxInt)
	if err != nil || len(last.Items) != 0 || last.NextPage != nil {
		t.Fatalf("mobile page = %+v, %v; want an empty page", last, err)
	}
}

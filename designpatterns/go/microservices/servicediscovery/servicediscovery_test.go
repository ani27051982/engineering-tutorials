// Unit tests for servicediscovery.go in the servicediscovery package.
//
// Author: Animesh Kumar Dubey

package servicediscovery_test

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/servicediscovery"
)

// clock is a fake clock moved by hand, so expiry is tested without sleeping.
type clock struct{ t time.Time }

func (c *clock) Now() time.Time          { return c.t }
func (c *clock) Advance(d time.Duration) { c.t = c.t.Add(d) }

func newRegistry(t *testing.T, ttl time.Duration) (*servicediscovery.Registry, *clock) {
	t.Helper()
	c := &clock{t: time.UnixMilli(0)}
	r, err := servicediscovery.NewRegistry(ttl, c.Now)
	if err != nil {
		t.Fatal(err)
	}
	return r, c
}

func mustRegister(t *testing.T, r *servicediscovery.Registry, service, id, addr string) {
	t.Helper()
	if err := r.Register(service, id, addr); err != nil {
		t.Fatal(err)
	}
}

func ids(t *testing.T, r *servicediscovery.Registry, service string) []string {
	t.Helper()
	list, err := r.HealthyInstances(service)
	if err != nil {
		t.Fatal(err)
	}
	out := []string{}
	for _, in := range list {
		out = append(out, in.InstanceID)
	}
	return out
}

func TestHealthyInstancesAreSortedByID(t *testing.T) {
	r, _ := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-2", "b")
	mustRegister(t, r, "orders", "o-1", "a")
	if got := ids(t, r, "orders"); !reflect.DeepEqual(got, []string{"o-1", "o-2"}) {
		t.Fatalf("got %v", got)
	}
}

func TestInstanceExpiresExactlyAtTheTTL(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-1", "a")
	c.Advance(999 * time.Millisecond)
	if got := ids(t, r, "orders"); len(got) != 1 {
		t.Fatalf("still alive just before the ttl: %v", got)
	}
	c.Advance(time.Millisecond)
	if _, err := r.HealthyInstances("orders"); !errors.Is(err, servicediscovery.ErrNoHealthyInstance) {
		t.Fatalf("want ErrNoHealthyInstance, got %v", err)
	}
}

func TestHeartbeatExtendsTheLease(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-1", "a")
	c.Advance(800 * time.Millisecond)
	if err := r.Heartbeat("orders", "o-1"); err != nil {
		t.Fatal(err)
	}
	c.Advance(800 * time.Millisecond)
	if got := ids(t, r, "orders"); len(got) != 1 {
		t.Fatalf("heartbeat did not extend the lease: %v", got)
	}
}

func TestHeartbeatForUnknownOrExpiredInstanceFails(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	if err := r.Heartbeat("orders", "nope"); !errors.Is(err, servicediscovery.ErrUnknownInstance) {
		t.Fatalf("unknown: got %v", err)
	}
	mustRegister(t, r, "orders", "o-1", "a")
	c.Advance(time.Second)
	if err := r.Heartbeat("orders", "o-1"); !errors.Is(err, servicediscovery.ErrUnknownInstance) {
		t.Fatalf("expired: got %v", err)
	}
	// The expired instance was removed, so the service is unknown now.
	if _, err := r.HealthyInstances("orders"); !errors.Is(err, servicediscovery.ErrUnknownService) {
		t.Fatalf("want ErrUnknownService, got %v", err)
	}
}

func TestReRegisterReplacesAddressAndRefreshes(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-1", "old")
	c.Advance(900 * time.Millisecond)
	mustRegister(t, r, "orders", "o-1", "new")
	c.Advance(900 * time.Millisecond)
	list, err := r.HealthyInstances("orders")
	if err != nil || len(list) != 1 || list[0].Address != "new" {
		t.Fatalf("got %v %v", list, err)
	}
}

func TestDeregisterIsIdempotent(t *testing.T) {
	r, _ := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-1", "a")
	if !r.Deregister("orders", "o-1") || r.Deregister("orders", "o-1") {
		t.Fatal("want true then false")
	}
}

func TestEvictExpiredCountsRemovedInstances(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	mustRegister(t, r, "orders", "o-1", "a")
	mustRegister(t, r, "users", "u-1", "b")
	c.Advance(500 * time.Millisecond)
	mustRegister(t, r, "users", "u-2", "c")
	c.Advance(500 * time.Millisecond)
	if n := r.EvictExpired(); n != 2 {
		t.Fatalf("evicted %d, want 2", n)
	}
	if n := r.EvictExpired(); n != 0 {
		t.Fatalf("evicted %d, want 0", n)
	}
}

func TestInvalidArguments(t *testing.T) {
	r, _ := newRegistry(t, time.Second)
	for _, args := range [][3]string{{"", "i", "a"}, {"s", "", "a"}, {"s", "i", ""}} {
		if err := r.Register(args[0], args[1], args[2]); !errors.Is(err, servicediscovery.ErrInvalidArgument) {
			t.Errorf("Register%v: got %v", args, err)
		}
	}
	if _, err := servicediscovery.NewRegistry(0, time.Now); !errors.Is(err, servicediscovery.ErrInvalidArgument) {
		t.Errorf("ttl 0: got %v", err)
	}
}

func TestClientRoundRobinsAndSkipsExpiredInstances(t *testing.T) {
	r, c := newRegistry(t, time.Second)
	client := servicediscovery.NewClient(r)
	mustRegister(t, r, "orders", "a", "addr-a")
	mustRegister(t, r, "orders", "b", "addr-b")
	mustRegister(t, r, "orders", "c", "addr-c")
	next := func() string {
		in, err := client.NextInstance("orders")
		if err != nil {
			t.Fatal(err)
		}
		return in.Address
	}
	got := []string{next(), next(), next(), next()}
	if !reflect.DeepEqual(got, []string{"addr-a", "addr-b", "addr-c", "addr-a"}) {
		t.Fatalf("got %v", got)
	}
	c.Advance(500 * time.Millisecond)
	_ = r.Heartbeat("orders", "a")
	_ = r.Heartbeat("orders", "c")
	c.Advance(500 * time.Millisecond) // b expires; counter is 4, healthy [a c]
	got = []string{next(), next(), next()}
	if !reflect.DeepEqual(got, []string{"addr-a", "addr-c", "addr-a"}) {
		t.Fatalf("after expiry got %v", got)
	}
}

func TestClientErrorsDoNotAdvanceTheCounter(t *testing.T) {
	r, _ := newRegistry(t, time.Second)
	client := servicediscovery.NewClient(r)
	if _, err := client.NextInstance("orders"); !errors.Is(err, servicediscovery.ErrUnknownService) {
		t.Fatalf("got %v", err)
	}
	mustRegister(t, r, "orders", "a", "addr-a")
	mustRegister(t, r, "orders", "b", "addr-b")
	if in, _ := client.NextInstance("orders"); in.Address != "addr-a" {
		t.Fatalf("got %v", in)
	}
}

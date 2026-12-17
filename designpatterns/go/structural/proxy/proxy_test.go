// Unit tests for proxy.go in the proxy package.
//
// Author: Animesh Kumar Dubey

package proxy_test

import (
	"errors"
	"testing"
	"time"

	"tutorials/designpatterns/structural/proxy"
)

// fakeClock is a manually advanced clock.
type fakeClock struct{ t time.Time }

func (c *fakeClock) Now() time.Time          { return c.t }
func (c *fakeClock) Advance(d time.Duration) { c.t = c.t.Add(d) }

func noSleep(time.Duration) {}

func newBackend() *proxy.SlowDataService {
	return proxy.NewSlowDataService(map[string]string{"user/1": "Ada", "admin/keys": "secret"}, time.Second, noSleep)
}

func TestCacheHitSkipsBackend(t *testing.T) {
	backend := newBackend()
	clock := &fakeClock{t: time.Unix(0, 0)}
	p := proxy.NewCachingProxy(backend, time.Minute, clock.Now)
	for range 3 {
		if v, err := p.Fetch("user/1"); err != nil || v != "Ada" {
			t.Fatalf("Fetch = %q, %v", v, err)
		}
	}
	if backend.Calls() != 1 {
		t.Fatalf("backend calls = %d, want 1", backend.Calls())
	}
	if h, m := p.Stats(); h != 2 || m != 1 {
		t.Fatalf("stats = %d hits, %d misses", h, m)
	}
}

func TestEntryExpiresAfterTTL(t *testing.T) {
	backend := newBackend()
	clock := &fakeClock{t: time.Unix(0, 0)}
	p := proxy.NewCachingProxy(backend, time.Minute, clock.Now)
	p.Fetch("user/1")
	backend.Update("user/1", "Grace")
	clock.Advance(time.Minute - time.Nanosecond)
	if v, _ := p.Fetch("user/1"); v != "Ada" {
		t.Fatalf("expected stale cached value, got %q", v)
	}
	clock.Advance(time.Nanosecond) // exactly at expiry: no longer fresh
	if v, _ := p.Fetch("user/1"); v != "Grace" {
		t.Fatalf("expected refreshed value, got %q", v)
	}
	if backend.Calls() != 2 {
		t.Fatalf("backend calls = %d", backend.Calls())
	}
}

func TestErrorsAreNotCached(t *testing.T) {
	backend := newBackend()
	clock := &fakeClock{t: time.Unix(0, 0)}
	p := proxy.NewCachingProxy(backend, time.Minute, clock.Now)
	if _, err := p.Fetch("user/2"); !errors.Is(err, proxy.ErrNotFound) {
		t.Fatalf("err = %v", err)
	}
	backend.Update("user/2", "Linus")
	if v, err := p.Fetch("user/2"); err != nil || v != "Linus" {
		t.Fatalf("Fetch after fix = %q, %v", v, err)
	}
}

func TestInvalidate(t *testing.T) {
	backend := newBackend()
	clock := &fakeClock{t: time.Unix(0, 0)}
	p := proxy.NewCachingProxy(backend, time.Hour, clock.Now)
	p.Fetch("user/1")
	backend.Update("user/1", "Grace")
	p.Invalidate("user/1")
	if v, _ := p.Fetch("user/1"); v != "Grace" {
		t.Fatalf("got %q after invalidate", v)
	}
}

func TestProtectionProxy(t *testing.T) {
	backend := newBackend()
	guest := proxy.NewProtectionProxy(backend, "guest")
	if _, err := guest.Fetch("admin/keys"); !errors.Is(err, proxy.ErrForbidden) {
		t.Fatalf("err = %v", err)
	}
	if backend.Calls() != 0 {
		t.Fatal("forbidden call reached the backend")
	}
	if v, err := guest.Fetch("user/1"); err != nil || v != "Ada" {
		t.Fatalf("guest user read = %q, %v", v, err)
	}
	admin := proxy.NewProtectionProxy(backend, "admin")
	if v, err := admin.Fetch("admin/keys"); err != nil || v != "secret" {
		t.Fatalf("admin read = %q, %v", v, err)
	}
}

func TestProxiesStack(t *testing.T) {
	backend := newBackend()
	clock := &fakeClock{t: time.Unix(0, 0)}
	var svc proxy.DataService = proxy.NewProtectionProxy(proxy.NewCachingProxy(backend, time.Minute, clock.Now), "admin")
	svc.Fetch("admin/keys")
	svc.Fetch("admin/keys")
	if backend.Calls() != 1 {
		t.Fatalf("calls = %d", backend.Calls())
	}
}

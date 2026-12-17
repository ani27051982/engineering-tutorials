// Command demo runs the Proxy lesson and prints each step.
//
// A CachingProxy and a ProtectionProxy both implement DataService, so they
// can stand in front of the slow service (and of each other). The demo uses a
// fake clock and a sleeper that only records time, so the TTL expiry and the
// saved backend calls are shown without any real waiting.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/proxy/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"time"

	"tutorials/designpatterns/structural/proxy"
)

func main() {
	fmt.Println("== Proxy ==")
	var slept time.Duration
	sleep := func(d time.Duration) { slept += d } // records latency instead of waiting
	now := time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)
	clock := func() time.Time { return now }

	backend := proxy.NewSlowDataService(map[string]string{
		"user/1":        "Ada",
		"admin/payroll": "secret",
	}, 200*time.Millisecond, sleep)
	cache := proxy.NewCachingProxy(backend, time.Minute, clock)

	for i := 1; i <= 3; i++ {
		v, _ := cache.Fetch("user/1")
		hits, misses := cache.Stats()
		fmt.Printf("cache.Fetch(user/1) #%d -> %q (hits %d, misses %d, backend calls %d, simulated wait %v)\n",
			i, v, hits, misses, backend.Calls(), slept)
	}

	// A cached value can be stale: the backend changed, the cache did not.
	backend.Update("user/1", "Ada Lovelace")
	v, _ := cache.Fetch("user/1")
	fmt.Printf("backend.Update; cache.Fetch -> %q (stale until TTL or Invalidate)\n", v)
	now = now.Add(time.Minute) // TTL reached: the entry has expired
	v, _ = cache.Fetch("user/1")
	fmt.Printf("clock +1m; cache.Fetch -> %q (backend calls %d)\n", v, backend.Calls())

	// Errors are not cached: every miss goes to the backend again.
	if _, err := cache.Fetch("user/2"); err != nil {
		fmt.Printf("cache.Fetch(user/2) -> error: %v\n", err)
	}

	// The protection proxy wraps the caching proxy: proxies compose.
	guest := proxy.NewProtectionProxy(cache, "guest")
	admin := proxy.NewProtectionProxy(cache, "admin")
	if _, err := guest.Fetch("admin/payroll"); err != nil {
		fmt.Printf("guest.Fetch(admin/payroll) -> error: %v\n", err)
	}
	v, _ = admin.Fetch("admin/payroll")
	fmt.Printf("admin.Fetch(admin/payroll) -> %q\n", v)
	v, _ = guest.Fetch("user/1")
	fmt.Printf("guest.Fetch(user/1) -> %q\n", v)
}

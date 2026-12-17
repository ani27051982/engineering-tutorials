// Command demo runs the Service Discovery lesson and prints each step.
//
// Instances register with a Registry and keep themselves alive with
// heartbeats; an instance whose last heartbeat is older than the TTL stops
// being returned. A Client asks the registry for healthy instances and
// rotates through them (client-side round robin). A manual clock replaces
// real time, so expiry happens exactly when the demo moves the clock.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/servicediscovery/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"time"

	sd "tutorials/designpatterns/microservices/servicediscovery"
)

func main() {
	fmt.Println("== Service discovery ==")
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	reg, _ := sd.NewRegistry(30*time.Second, func() time.Time { return now })
	client := sd.NewClient(reg)

	_ = reg.Register("orders", "orders-1", "10.0.0.1:8080")
	_ = reg.Register("orders", "orders-2", "10.0.0.2:8080")
	_ = reg.Register("orders", "orders-3", "10.0.0.3:8080")

	pick := func(label string, n int) {
		var got []string
		for i := 0; i < n; i++ {
			in, err := client.NextInstance("orders")
			if err != nil {
				fmt.Printf("%s -> error: %v\n", label, err)
				return
			}
			got = append(got, in.InstanceID)
		}
		fmt.Printf("%s -> %v\n", label, got)
	}
	pick("NextInstance x4 (round robin)", 4)

	// 20 s later only orders-1 and orders-2 heartbeat; at 30 s orders-3 has
	// been silent for a full TTL and drops out.
	now = now.Add(20 * time.Second)
	_ = reg.Heartbeat("orders", "orders-1")
	_ = reg.Heartbeat("orders", "orders-2")
	now = now.Add(10 * time.Second)
	healthy, _ := reg.HealthyInstances("orders")
	fmt.Printf("t=30s HealthyInstances -> %d (orders-3 missed its heartbeat)\n", len(healthy))
	pick("NextInstance x2", 2)
	fmt.Printf("EvictExpired() -> removed %d\n", reg.EvictExpired())

	// Edge case: a heartbeat that arrives after expiry does not revive the
	// instance; it has to register again.
	now = now.Add(time.Minute)
	if err := reg.Heartbeat("orders", "orders-1"); err != nil {
		fmt.Printf("late Heartbeat(orders-1) -> error: %v\n", err)
	}
	pick("t=90s NextInstance", 1)

	fmt.Printf("Deregister(orders-2) -> %v\n", reg.Deregister("orders", "orders-2"))
	if _, err := client.NextInstance("payments"); err != nil {
		fmt.Printf("NextInstance(payments) -> error: %v\n", err)
	}
	if err := reg.Register("orders", "", "x"); err != nil {
		fmt.Printf("Register(blank id) -> error: %v\n", err)
	}
}

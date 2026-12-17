// Command demo runs the Health Check lesson and prints each step.
//
// Liveness answers "is the process alive?" and never looks at dependencies;
// readiness answers "should traffic come here?" by checking each component.
// A failing non-critical component makes the service DEGRADED (still 200);
// a failing critical one makes it DOWN (503). Results are cached for a TTL
// so a burst of probes does not hammer the database. A manual clock stands
// in for real time.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/healthcheck/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/healthcheck"
)

func main() {
	fmt.Println("== Health check ==")
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	hc, _ := healthcheck.New(func() time.Time { return now }, 10*time.Second, nil)

	dbUp := true
	dbChecks := 0
	_ = hc.Register("database", true, func() (healthcheck.CheckResult, error) {
		dbChecks++
		if !dbUp {
			return healthcheck.CheckResult{}, errors.New("connection refused")
		}
		return healthcheck.Up("5 connections"), nil
	})
	_ = hc.Register("cache", false, func() (healthcheck.CheckResult, error) {
		return healthcheck.Up("hit rate 93%"), nil
	})
	_ = hc.Register("search", false, func() (healthcheck.CheckResult, error) {
		// A non-critical check that blows up: it is reported as DOWN and only
		// degrades the service; the panic does not escape.
		panic("index missing")
	})

	ready := func(label string) {
		r := hc.Readiness()
		fmt.Printf("%s -> %s (HTTP %d)", label, r.Status, r.HTTPStatus)
		for _, name := range []string{"cache", "database", "search"} {
			c := r.Components[name]
			fmt.Printf(" | %s %s %q", name, c.Status, c.Details)
		}
		fmt.Printf(" | db checks %d\n", dbChecks)
	}

	l := hc.Liveness()
	fmt.Printf("Liveness -> %s (HTTP %d)\n", l.Status, l.HTTPStatus)
	ready("Readiness")

	// Within the TTL the cached results are reused: the database is not hit again.
	dbUp = false
	now = now.Add(5 * time.Second)
	ready("t+5s Readiness (cached)")

	now = now.Add(5 * time.Second)
	ready("t+10s Readiness (db down)")
	// Liveness stays UP: restarting the process would not fix the database.
	l = hc.Liveness()
	fmt.Printf("Liveness while db is down -> %s (HTTP %d)\n", l.Status, l.HTTPStatus)

	if err := hc.Register("cache", false, nil); err != nil {
		fmt.Printf("Register(cache again) -> error: %v\n", err)
	}
	if _, err := healthcheck.New(func() time.Time { return now }, -time.Second, nil); err != nil {
		fmt.Printf("New(ttl -1s) -> error: %v\n", err)
	}
}

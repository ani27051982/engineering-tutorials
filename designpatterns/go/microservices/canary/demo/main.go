// Command demo runs the Canary Release lesson and prints each step.
//
// A new version gets a growing share of users (1, 5, 25, 50, 100 %). Users
// are placed by a stable FNV-1a hash bucket, so the same user always sees the
// same version and raising the percentage only adds users. If the canary's
// error rate in the current stage passes the threshold, the release rolls
// itself back. Versions are in-process handlers; nothing is random.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/canary/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/canary"
)

func handler(name string, failCheckout bool) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if failCheckout && r.Path == "/checkout" {
			return apigateway.Response{Status: 500, Body: name + " crashed"}, nil
		}
		return apigateway.Response{Status: 200, Body: name}, nil
	})
}

func main() {
	fmt.Println("== Canary ==")
	fmt.Printf("FNV1a32(\"a\") -> %d; StableBucket(user-7) -> %d\n", canary.FNV1a32("a"), canary.StableBucket("user-7"))

	users := make([]string, 40)
	for i := range users {
		users[i] = fmt.Sprintf("user-%d", i)
	}
	countCanary := func(c *canary.CanaryRelease) int {
		n := 0
		for _, u := range users {
			if c.Route(u) == canary.Canary {
				n++
			}
		}
		return n
	}

	// Release 1: the canary breaks checkout. Threshold 100 per mille = 10 %,
	// judged once the stage has at least 5 canary requests.
	rel, _ := canary.New(handler("v1", false), handler("v2", true), 100, 5)
	fmt.Printf("state %s, %d%% -> %d of %d users on canary\n", rel.State(), rel.Percent(), countCanary(rel), len(users))
	var early []string // users on the canary at 5 %
	for i := 0; i < 3; i++ {
		p, _ := rel.Promote()
		fmt.Printf("Promote() -> %d%% (%s): %d of %d users on canary\n", p, rel.State(), countCanary(rel), len(users))
		if p == 5 {
			for _, u := range users {
				if rel.Route(u) == canary.Canary {
					early = append(early, u)
				}
			}
		}
	}
	// Stable buckets: raising the share only adds users, nobody flips back.
	for _, u := range early {
		fmt.Printf("%s (bucket %d) was on canary at 5%% -> at 25%% routes to %s\n", u, canary.StableBucket(u), rel.Route(u))
	}
	for _, u := range users {
		_, _ = rel.Serve(u, apigateway.Request{Method: "GET", Path: "/checkout"})
		if rel.State() == canary.RolledBack {
			break // the release stopped itself; everyone is back on stable
		}
	}
	m, _ := rel.Metrics(canary.Canary)
	fmt.Printf("serve /checkout -> state %s, %d%%; canary requests %d, errors %d\n", rel.State(), rel.Percent(), m.Requests, m.Errors)
	if _, err := rel.Promote(); err != nil {
		fmt.Printf("Promote() after rollback -> error: %v\n", err)
	}

	// Release 2: a healthy canary goes all the way.
	good, _ := canary.New(handler("v1", false), handler("v3", false), 100, 5)
	for good.State() != canary.Complete {
		_, _ = good.Promote()
		for _, u := range users {
			_, _ = good.Serve(u, apigateway.Request{Method: "GET", Path: "/checkout"})
		}
	}
	m, _ = good.Metrics(canary.Canary)
	fmt.Printf("healthy release -> state %s, %d%%; canary requests %d, errors %d\n", good.State(), good.Percent(), m.Requests, m.Errors)

	// Edge case: the stable version's errors never count against the canary.
	_ = good.Record(canary.Stable, false)
	fmt.Printf("Record(stable, failed) -> state still %s\n", good.State())

	if err := good.Record("beta", true); err != nil {
		fmt.Printf("Record(beta) -> error: %v\n", err)
	}
	if _, err := canary.New(nil, nil, 2000, 1); err != nil {
		fmt.Printf("New(threshold 2000) -> error: %v\n", err)
	}
}

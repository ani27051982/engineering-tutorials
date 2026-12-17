//go:build integration

// Integration tests: release pipeline.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"fmt"
	"strings"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bluegreen"
	"tutorials/designpatterns/microservices/canary"
	"tutorials/designpatterns/microservices/featureflags"
	"tutorials/designpatterns/microservices/sidecar"
	"tutorials/designpatterns/microservices/stranglerfig"
)

const userHeader = "X-User-Id"

func monolith(r apigateway.Request) (apigateway.Response, error) {
	return apigateway.Response{Status: 200, Body: "order page " + r.Path}, nil
}

// ordersService is one version of the new orders service. It knows nothing
// about tokens, retries or metrics: the sidecar adds those.
func ordersService(t *testing.T, flags *featureflags.FeatureFlags, broken bool) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == "/health" {
			return apigateway.Response{Status: 200, Body: "ok"}, nil
		}
		if r.Headers[sidecar.AuthorizationHeader] != "Bearer orders-token" {
			t.Errorf("request reached the service without the sidecar's token: %v", r.Headers)
		}
		if broken {
			return apigateway.Response{Status: 500, Body: "crashed"}, nil
		}
		body := "order page " + r.Path
		if flags != nil && flags.IsEnabled("express-shipping", featureflags.EvaluationContext{UserID: r.Headers[userHeader]}, false) {
			body += " +express"
		}
		return apigateway.Response{Status: 200, Body: body}, nil
	})
}

// swappable lets the test change what the sidecar fronts (blue/green, then a
// canary, then blue/green again) without the sidecar or router noticing.
type swappable struct{ target apigateway.Handler }

func (s *swappable) Handle(r apigateway.Request) (apigateway.Response, error) {
	return s.target.Handle(r)
}

// viaCanary routes by the user header through a canary release.
func viaCanary(rel *canary.CanaryRelease) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		return rel.Serve(r.Headers[userHeader], r)
	})
}

// TestReleasePipeline takes one release of the orders service through all
// five deployment patterns:
//
//  1. strangler fig: /orders is shadowed (no mismatches), then migrated;
//  2. sidecar: the new service is reached only through its sidecar (token,
//     request ids, one GET retry, metrics);
//  3. blue/green: orders v1 runs on blue;
//  4. feature flags: "express shipping" ships dark behind a flag;
//  5. canary: a broken v2.0 is rolled back by its first error (the sidecar's
//     retry then lands on stable, so the user never sees it); the fixed
//     v2.1 is promoted 1 -> 5 -> 25 -> 50 -> 100 %;
//  6. blue/green cut-over to v2.1, the flag is opened and killed, and
//     finally blue/green rolls back to v1.
func TestReleasePipeline(t *testing.T) {
	users := make([]string, 40)
	for i := range users {
		users[i] = fmt.Sprintf("user-%d", i+1)
	}
	flags := featureflags.New()
	express := featureflags.NewFlagDefinition("express-shipping")
	express.Allowlist = []string{"user-1"}
	if err := flags.Define(express); err != nil {
		t.Fatal(err)
	}
	deployment := bluegreen.New("v1", ordersService(t, nil, false), "")
	entry := &swappable{target: deployment}
	car := sidecar.New(entry, sidecar.SidecarConfig{AuthToken: "orders-token", RetryIdempotent: true}, nil)
	router := stranglerfig.New(apigateway.HandlerFunc(monolith), car)
	modernRequests := 0
	get := func(user, path string) apigateway.Response {
		t.Helper()
		resp, err := router.Handle(apigateway.Request{Method: "GET", Path: path, Headers: map[string]string{userHeader: user}})
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	// 1. Strangle /orders in: shadow first, then migrate.
	router.Shadow("/orders")
	if resp := get("user-5", "/orders/42"); resp.Body != "order page /orders/42" {
		t.Fatal(resp)
	}
	modernRequests++
	if len(router.Mismatches()) != 0 {
		t.Fatal(router.Mismatches())
	}
	router.Migrate("/orders")
	if router.Route("/orders/42") != stranglerfig.Modern || router.Route("/users/1") != stranglerfig.Legacy {
		t.Fatal("routing after migrate")
	}

	// 2. A broken v2.0 as a canary: the first canary error rolls it back.
	broken, err := canary.New(deployment, ordersService(t, flags, true), 100, 1)
	if err != nil {
		t.Fatal(err)
	}
	entry.target = viaCanary(broken)
	if p, _ := broken.Promote(); p != 1 {
		t.Fatal(p)
	}
	canaryUser := ""
	for _, u := range users {
		if broken.Route(u) == canary.Canary {
			canaryUser = u
			break
		}
	}
	resp := get(canaryUser, "/orders/42")
	modernRequests++
	// The sidecar retried the GET; by then the canary had rolled itself back.
	if resp.Status != 200 || broken.State() != canary.RolledBack {
		t.Fatalf("status %d, state %s", resp.Status, broken.State())
	}
	cm, _ := broken.Metrics(canary.Canary)
	sm, _ := broken.Metrics(canary.Stable)
	if cm.Errors != 1 || sm.Requests != 1 {
		t.Fatalf("canary %+v, stable %+v", cm, sm)
	}

	// 3. The fixed v2.1 goes through every stage with healthy traffic.
	fixed, err := canary.New(deployment, ordersService(t, flags, false), 100, 5)
	if err != nil {
		t.Fatal(err)
	}
	entry.target = viaCanary(fixed)
	seenExpress := map[string]bool{}
	for fixed.State() != canary.Complete {
		fixed.Promote()
		for _, u := range users {
			resp := get(u, "/orders/42")
			modernRequests++
			if resp.Status != 200 {
				t.Fatal(resp)
			}
			if strings.HasSuffix(resp.Body, "+express") {
				seenExpress[u] = true
			}
		}
	}
	if len(seenExpress) != 1 || !seenExpress["user-1"] {
		t.Fatalf("express seen by %v; shipped dark, only the allowlisted tester should see it", seenExpress)
	}
	if m, _ := fixed.Metrics(canary.Canary); m.Errors != 0 {
		t.Fatal(m)
	}

	// 4. Blue/green cut-over to v2.1 and retire the canary.
	if env, err := deployment.Deploy("v2.1", ordersService(t, flags, false)); err != nil || env != bluegreen.Green {
		t.Fatal(env, err)
	}
	if env, err := deployment.SwitchOver(); err != nil || env != bluegreen.Green {
		t.Fatal(env, err)
	}
	entry.target = deployment
	flags.SetRollout("express-shipping", 100)
	if !strings.HasSuffix(get("user-7", "/orders/42").Body, "+express") {
		t.Fatal("rollout 100 % should reach user-7")
	}
	flags.Kill("express-shipping")
	if strings.HasSuffix(get("user-1", "/orders/42").Body, "+express") {
		t.Fatal("killed flag still on")
	}
	modernRequests += 2

	// 5. Instant rollback to v1 on blue.
	if env, err := deployment.Rollback(); err != nil || env != bluegreen.Blue {
		t.Fatal(env, err)
	}
	flags.Enable("express-shipping")
	if body := get("user-1", "/orders/42").Body; body != "order page /orders/42" {
		t.Fatal(body)
	}
	modernRequests++

	// The sidecar saw every request to the new service and no error survived.
	metrics := car.Metrics()
	if len(metrics) != 1 || metrics[0] != (sidecar.RouteMetrics{Route: "GET /orders/42", Count: modernRequests, Errors: 0}) {
		t.Fatalf("metrics = %+v, want %d requests", metrics, modernRequests)
	}
	if body := get("user-1", "/users/1").Body; body != "order page /users/1" {
		t.Fatal(body)
	}
	if car.Metrics()[0].Count != modernRequests {
		t.Fatal("a legacy request went through the sidecar")
	}
}

// Unit tests for canary.go in the canary package.
//
// Author: Animesh Kumar Dubey

package canary_test

import (
	"errors"
	"fmt"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/canary"
)

func answer(status int, body string) apigateway.Handler {
	return apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Status: status, Body: body}, nil
	})
}

func release(t *testing.T, threshold, minRequests int) *canary.CanaryRelease {
	t.Helper()
	r, err := canary.New(answer(200, "stable"), answer(200, "canary"), threshold, minRequests)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func users(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("user-%d", i+1)
	}
	return out
}

func TestFNV1a32KnownVectors(t *testing.T) {
	for key, want := range map[string]uint32{"": 2166136261, "a": 3826002220, "foobar": 3214735720, "user-1": 4115888500} {
		if got := canary.FNV1a32(key); got != want {
			t.Errorf("FNV1a32(%q) = %d, want %d", key, got, want)
		}
	}
}

func TestBucketsAreInRange(t *testing.T) {
	for _, u := range users(200) {
		if b := canary.StableBucket(u); b < 0 || b > 99 || canary.StableBucket(u) != b {
			t.Fatalf("bucket(%s) = %d", u, b)
		}
	}
}

func TestPromotionWalksTheStages(t *testing.T) {
	r := release(t, 50, 1)
	if r.State() != canary.Pending || r.Percent() != 0 {
		t.Fatal("not pending at 0")
	}
	var seen []int
	for r.State() != canary.Complete {
		p, err := r.Promote()
		if err != nil {
			t.Fatal(err)
		}
		seen = append(seen, p)
	}
	if fmt.Sprint(seen) != fmt.Sprint(canary.CanaryStages[:]) {
		t.Fatal(seen)
	}
	if _, err := r.Promote(); !errors.Is(err, canary.ErrFinished) {
		t.Fatal(err)
	}
	if r.Route("anyone") != canary.Canary {
		t.Fatal("100 % should route everyone to the canary")
	}
}

func TestShareRoughlyFollowsThePercentage(t *testing.T) {
	r := release(t, 50, 1)
	r.Promote()
	r.Promote()
	r.Promote() // 25 %
	on := 0
	for _, u := range users(1000) {
		if r.Route(u) == canary.Canary {
			on++
		}
	}
	if on < 180 || on > 320 {
		t.Fatalf("%d of 1000 on the canary", on)
	}
}

func TestCanaryGroupOnlyGrows(t *testing.T) {
	r := release(t, 50, 1)
	before := map[string]bool{}
	for range 4 {
		r.Promote()
		now := map[string]bool{}
		for _, u := range users(300) {
			if r.Route(u) == canary.Canary {
				now[u] = true
			}
		}
		for u := range before {
			if !now[u] {
				t.Fatalf("%s left the canary", u)
			}
		}
		before = now
	}
}

func TestAutomaticRollbackAboveTheThreshold(t *testing.T) {
	r := release(t, 100, 10)
	r.Promote()
	for i := range 9 {
		r.Record(canary.Canary, i != 0)
	}
	if r.State() != canary.Running {
		t.Fatal("judged before min requests")
	}
	r.Record(canary.Canary, false) // 2 in 10 = 200 per mille > 100
	m, _ := r.Metrics(canary.Canary)
	if r.State() != canary.RolledBack || r.Percent() != 0 || m != (canary.VersionMetrics{Requests: 10, Errors: 2}) {
		t.Fatalf("state %s, percent %d, metrics %+v", r.State(), r.Percent(), m)
	}
}

func TestStableErrorsNeverCount(t *testing.T) {
	r := release(t, 0, 1)
	r.Promote()
	r.Record(canary.Stable, false)
	if r.State() != canary.Running || r.StageMetrics() != (canary.VersionMetrics{}) {
		t.Fatal("stable error counted")
	}
}

func TestManualRollbackIsTerminal(t *testing.T) {
	r := release(t, 50, 1)
	if err := r.Rollback(); err != nil || r.State() != canary.RolledBack {
		t.Fatal(err)
	}
	if err := r.Rollback(); !errors.Is(err, canary.ErrAlreadyRolledBack) {
		t.Fatal(err)
	}
	if _, err := r.Promote(); !errors.Is(err, canary.ErrFinished) {
		t.Fatal(err)
	}
}

func TestServeRoutesRecordsAndRollsBack(t *testing.T) {
	r, _ := canary.New(answer(200, "stable"), answer(500, "canary"), 0, 1)
	r.Promote() // 1 %: user-1 (bucket 0) is on the canary
	req := apigateway.Request{Method: "GET", Path: "/"}
	if resp, _ := r.Serve("user-2", req); resp.Body != "stable" {
		t.Fatal(resp)
	}
	if resp, _ := r.Serve("user-1", req); resp.Status != 500 || r.State() != canary.RolledBack {
		t.Fatal(resp, r.State())
	}
	if resp, _ := r.Serve("user-1", req); resp.Body != "stable" {
		t.Fatal(resp)
	}
	if m, _ := r.Metrics(canary.Stable); m != (canary.VersionMetrics{Requests: 2}) {
		t.Fatal(m)
	}
}

func TestHandlerErrorCountsAsFailureAnd502(t *testing.T) {
	crash := apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("segfault")
	})
	r, _ := canary.New(answer(200, "s"), crash, 1000, 1)
	r.Promote()
	resp, err := r.Serve("user-1", apigateway.Request{Path: "/"})
	if err != nil || resp.Status != 502 || resp.Body != "canary error: segfault" {
		t.Fatal(resp, err)
	}
	if m, _ := r.Metrics(canary.Canary); m != (canary.VersionMetrics{Requests: 1, Errors: 1}) || r.State() != canary.Running {
		t.Fatal(m, r.State())
	}
}

func TestInvalidSettings(t *testing.T) {
	for _, c := range [][2]int{{-1, 1}, {1001, 1}, {50, 0}} {
		if _, err := canary.New(answer(200, ""), answer(200, ""), c[0], c[1]); !errors.Is(err, canary.ErrInvalidConfig) {
			t.Errorf("New(%v) = %v", c, err)
		}
	}
}

func TestUnknownVersion(t *testing.T) {
	r := release(t, 50, 1)
	if err := r.Record("beta", true); !errors.Is(err, canary.ErrUnknownVersion) {
		t.Fatal(err)
	}
	if _, err := r.Metrics("beta"); !errors.Is(err, canary.ErrUnknownVersion) {
		t.Fatal(err)
	}
}

func TestStateStrings(t *testing.T) {
	got := fmt.Sprint(canary.Pending, canary.Running, canary.Complete, canary.RolledBack)
	if got != "PENDING RUNNING COMPLETE ROLLED_BACK" {
		t.Fatal(got)
	}
}

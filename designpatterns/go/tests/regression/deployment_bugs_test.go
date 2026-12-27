//go:build regression

// Regression tests: deployment bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regressions for the deployment patterns. Each test name says which
// bug it guards against; read the comment before "fixing" a failing test.

import (
	"errors"
	"fmt"
	"slices"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bluegreen"
	"tutorials/designpatterns/microservices/canary"
	"tutorials/designpatterns/microservices/featureflags"
	"tutorials/designpatterns/microservices/sidecar"
	"tutorials/designpatterns/microservices/stranglerfig"
)

func answer(status int, body string) apigateway.Handler {
	return handlerFunc(func(apigateway.Request) apigateway.Response { return apigateway.Response{Status: status, Body: body} })
}

// Bug: retrying every failed request repeats non-idempotent writes (two orders).
func TestRegressionSidecarMustNotRetryAPost(t *testing.T) {
	var calls []string
	s := sidecar.New(handlerFunc(func(r apigateway.Request) apigateway.Response {
		calls = append(calls, r.Method)
		return apigateway.Response{Status: 503}
	}), sidecar.SidecarConfig{AuthToken: "t", RetryIdempotent: true}, nil)
	s.Handle(apigateway.Request{Method: "POST", Path: "/orders"})
	if !slices.Equal(calls, []string{"POST"}) {
		t.Fatalf("calls = %v", calls)
	}
}

// Bug: counting attempts instead of requests inflates traffic and error rates.
func TestRegressionSidecarCountsARetriedRequestOnce(t *testing.T) {
	statuses := []int{500, 200}
	s := sidecar.New(handlerFunc(func(apigateway.Request) apigateway.Response {
		st := statuses[0]
		statuses = statuses[1:]
		return apigateway.Response{Status: st}
	}), sidecar.SidecarConfig{RetryIdempotent: true}, nil)
	s.Handle(apigateway.Request{Method: "GET", Path: "/orders"})
	if got := s.Metrics(); len(got) != 1 || got[0].Count != 1 || got[0].Errors != 0 {
		t.Fatalf("metrics = %+v", got)
	}
}

// Bug: a case-sensitive lookup ignores "x-request-id" and forwards two id headers.
func TestRegressionSidecarLowercaseClientRequestIDIsKeptNotDuplicated(t *testing.T) {
	var seen map[string]string
	s := sidecar.New(handlerFunc(func(r apigateway.Request) apigateway.Response {
		seen = r.Headers
		return apigateway.Response{Status: 200}
	}), sidecar.SidecarConfig{}, nil)
	s.Handle(apigateway.Request{Method: "GET", Path: "/", Headers: map[string]string{"x-request-id": "trace-1"}})
	if len(seen) != 1 || seen[apigateway.RequestIDHeader] != "trace-1" {
		t.Fatalf("headers = %v", seen)
	}
}

// Bug: shadowing a POST makes the modern service perform the write a second time.
func TestRegressionStranglerShadowMustNotDuplicateWrites(t *testing.T) {
	modernCalls := 0
	r := stranglerfig.New(answer(200, "ok"), handlerFunc(func(apigateway.Request) apigateway.Response {
		modernCalls++
		return apigateway.Response{Status: 200}
	}))
	r.Shadow("/orders")
	r.Handle(apigateway.Request{Method: "POST", Path: "/orders"})
	if modernCalls != 0 {
		t.Fatalf("modern called %d times", modernCalls)
	}
}

// Bug: a bare strings.HasPrefix("/orders") migrates "/ordersx" by accident.
func TestRegressionStranglerPrefixMustNotMatchInsideASegment(t *testing.T) {
	r := stranglerfig.New(answer(200, ""), answer(200, ""))
	r.Migrate("/orders")
	if got := r.Route("/ordersx"); got != stranglerfig.Legacy {
		t.Fatalf("Route(/ordersx) = %s", got)
	}
}

// Bug: returning the shadow call's error breaks a route that legacy serves fine.
func TestRegressionStranglerShadowErrorMustNotReachTheUser(t *testing.T) {
	broken := apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("modern down")
	})
	r := stranglerfig.New(answer(200, "legacy"), broken)
	r.Shadow("/search")
	resp, err := r.Handle(apigateway.Request{Method: "GET", Path: "/search"})
	if err != nil || resp.Body != "legacy" {
		t.Fatalf("resp = %+v, err = %v", resp, err)
	}
	if got := r.Mismatches(); !slices.Equal(got, []string{"GET /search legacy=200:legacy modern=error"}) {
		t.Fatalf("mismatches = %v", got)
	}
}

// Bug: rolling back onto an environment that was redeployed serves an untested version.
func TestRegressionBlueGreenDeployAfterSwitchClearsTheRollbackTarget(t *testing.T) {
	d := bluegreen.New("v1", answer(200, "v1"), "")
	d.Deploy("v2", answer(200, "v2"))
	if _, err := d.SwitchOver(); err != nil {
		t.Fatal(err)
	}
	d.Deploy("v3-broken", answer(500, "v3"))
	if _, err := d.Rollback(); !errors.Is(err, bluegreen.ErrNoRollbackTarget) {
		t.Fatalf("err = %v", err)
	}
	if resp, _ := d.Handle(apigateway.Request{Path: "/"}); resp.Body != "v2" {
		t.Fatalf("serving %q", resp.Body)
	}
}

// Bug: setting the in-progress flag and not clearing it when the health
// check fails blocks every later deploy.
func TestRegressionBlueGreenFailedHealthCheckDoesNotLeaveASwitchInProgress(t *testing.T) {
	d := bluegreen.New("v1", answer(200, ""), "")
	d.Deploy("v2", answer(503, "starting"))
	if _, err := d.BeginSwitch(); !errors.Is(err, bluegreen.ErrUnhealthy) {
		t.Fatalf("err = %v", err)
	}
	if d.IsSwitching() {
		t.Fatal("still switching")
	}
	if env, err := d.Deploy("v2.1", answer(200, "")); err != nil || env != bluegreen.Green {
		t.Fatalf("deploy = %s, %v", env, err)
	}
}

// Bug: using >= instead of > rolls back a canary that is exactly within budget.
func TestRegressionCanaryRateExactlyAtTheThresholdDoesNotRollBack(t *testing.T) {
	rel, _ := canary.New(answer(200, ""), answer(200, ""), 100, 10)
	rel.Promote()
	for i := range 10 {
		rel.Record(canary.Canary, i != 0) // 1 error in 10 = exactly 100 per mille
	}
	if rel.State() != canary.Running {
		t.Fatalf("state = %s", rel.State())
	}
}

// Bug: hashing runes (range over a string) instead of UTF-8 bytes gives
// other languages' byte-based hashes a different bucket.
func TestRegressionCanaryHashUsesUTF8BytesNotRunes(t *testing.T) {
	if got := canary.FNV1a32("zoë"); got != 1125401212 {
		t.Fatalf("FNV1a32(zoë) = %d", got)
	}
	if got := canary.StableBucket("日本"); got != 21 {
		t.Fatalf("StableBucket(日本) = %d", got)
	}
}

// Bug: carrying errors from 1 % into 5 % rolls back a fixed canary for old failures.
func TestRegressionCanaryStageMetricsResetOnPromote(t *testing.T) {
	rel, _ := canary.New(answer(200, ""), answer(200, ""), 500, 2)
	rel.Promote()
	rel.Record(canary.Canary, false)
	rel.Promote()
	rel.Record(canary.Canary, true)
	rel.Record(canary.Canary, true)
	if rel.State() != canary.Running || rel.StageMetrics().Errors != 0 {
		t.Fatalf("state = %s, stage = %+v", rel.State(), rel.StageMetrics())
	}
}

// Bug: bucketing by user id alone gives every 30 % flag the very same 30 % of users.
func TestRegressionFlagsRolloutBucketIncludesTheFlagName(t *testing.T) {
	flags := featureflags.New()
	a, b := featureflags.NewFlagDefinition("new-checkout"), featureflags.NewFlagDefinition("dark-mode")
	a.RolloutPercent, b.RolloutPercent = 30, 30
	flags.Define(a)
	flags.Define(b)
	var onA, onB []bool
	for i := 1; i <= 12; i++ {
		ctx := featureflags.EvaluationContext{UserID: fmt.Sprintf("user-%d", i)}
		onA = append(onA, flags.IsEnabled("new-checkout", ctx, false))
		onB = append(onB, flags.IsEnabled("dark-mode", ctx, false))
	}
	if slices.Equal(onA, onB) {
		t.Fatal("both flags picked the same users")
	}
}

// Bug: an empty user id hashes to one fixed bucket, so all anonymous traffic flips together.
func TestRegressionFlagsAnonymousUserIsNeverInARolloutOrList(t *testing.T) {
	flags := featureflags.New()
	def := featureflags.NewFlagDefinition("search")
	def.Allowlist, def.RolloutPercent = []string{""}, 100
	flags.Define(def)
	if e := flags.Evaluate("search", featureflags.EvaluationContext{}, true); e.Reason != featureflags.ReasonDefault {
		t.Fatalf("reason = %s", e.Reason)
	}
}

// Bug: reading a missing map key gives "", so a rule comparing with "" matched
// every context that lacks the attribute.
func TestRegressionFlagsMissingAttributeDoesNotMatchAnEmptyRule(t *testing.T) {
	flags := featureflags.New()
	def := featureflags.NewFlagDefinition("beta")
	def.Rules = []featureflags.AttributeRule{{Attribute: "plan", Equals: "", Value: true}}
	flags.Define(def)
	if e := flags.Evaluate("beta", featureflags.EvaluationContext{UserID: "u"}, false); e.Reason != featureflags.ReasonDefault {
		t.Fatalf("reason = %s", e.Reason)
	}
}

// Bug: CompleteSwitch only looked at "a switch is reserved", which is already
// true while the health check runs, so users could be sent to a version nobody
// had verified.
func TestRegressionCompleteSwitchDuringTheHealthCheckIsRefused(t *testing.T) {
	ok := func(body string) apigateway.Handler {
		return apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
			return apigateway.Response{Status: 200, Body: body}, nil
		})
	}
	d := bluegreen.New("v1", ok("v1"), "")
	var completeErr, abortErr error
	_, _ = d.Deploy("v2", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		_, completeErr = d.CompleteSwitch() // another operator is too early
		abortErr = d.AbortSwitch()
		return apigateway.Response{Status: 503}, nil
	}))
	if _, err := d.BeginSwitch(); !errors.Is(err, bluegreen.ErrUnhealthy) {
		t.Fatalf("BeginSwitch = %v, want ErrUnhealthy", err)
	}
	if completeErr == nil || abortErr == nil {
		t.Fatalf("during the check: complete = %v, abort = %v, want errors", completeErr, abortErr)
	}
	if d.Live() != bluegreen.Blue || d.IsSwitching() {
		t.Fatalf("live = %s, switching = %v; want blue, false", d.Live(), d.IsSwitching())
	}
}

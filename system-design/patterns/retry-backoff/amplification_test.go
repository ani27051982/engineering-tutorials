// Retry amplification across layers, shown with the real Policy: 3 layers
// of 3 attempts turn one user request into 27 calls to a failing service,
// and the three fixes bring it back down.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"testing"
)

func layersOf(attempts []int, pushback bool, budget func() *Budget) []Layer {
	out := make([]Layer, len(attempts))
	for i, a := range attempts {
		p := &Policy{MaxAttempts: a, Sleep: NoSleep}
		if budget != nil {
			p.Budget = budget()
		}
		out[i] = Layer{Policy: p, Pushback: pushback}
	}
	return out
}

func bottomCalls(layers []Layer, requests int) (calls int) {
	down := func() Attempt { calls++; return Attempt{Status: 503} }
	for i := 0; i < requests; i++ {
		CallChain(context.Background(), layers, down)
	}
	return calls
}

func TestRetryAmplificationThreeLayersIs27x(t *testing.T) {
	if got := bottomCalls(layersOf([]int{3, 3, 3}, false, nil), 1); got != 27 {
		t.Fatalf("3 layers x 3 attempts sent %d calls to the bottom, want 27", got)
	}
}

func TestRetryAmplificationGrowsAsAttemptsToThePowerOfLayers(t *testing.T) {
	want := 1
	for n := 1; n <= 5; n++ {
		want *= 3
		attempts := make([]int, n)
		for i := range attempts {
			attempts[i] = 3
		}
		if got := bottomCalls(layersOf(attempts, false, nil), 1); got != want {
			t.Fatalf("%d layers: %d calls, want %d", n, got, want)
		}
	}
}

func TestRetryingAtOneLayerOnlyIs3x(t *testing.T) {
	if got := bottomCalls(layersOf([]int{3, 1, 1}, false, nil), 1); got != 3 {
		t.Fatalf("got %d", got)
	}
}

func TestPushbackStopsTheOuterLayers(t *testing.T) {
	if got := bottomCalls(layersOf([]int{3, 3, 3}, true, nil), 1); got != 3 {
		t.Fatalf("got %d: the layers above the one that gave up must not retry", got)
	}
}

func TestPushbackFromALayerThatDidNotRetryStopsAllRetries(t *testing.T) {
	// Only the top layer has retries left, and the layer below it says "do
	// not retry": nobody retries. Push-back belongs to the layer that retried.
	if got := bottomCalls(layersOf([]int{3, 1, 1}, true, nil), 1); got != 1 {
		t.Fatalf("got %d", got)
	}
}

func TestPerLayerBudgetsCapAmplification(t *testing.T) {
	budget := func() *Budget { return NewBudget(0.1, 10, 0) }
	got := float64(bottomCalls(layersOf([]int{3, 3, 3}, false, budget), 1000)) / 1000
	if got > 1.4 { // 1.1^3 = 1.331
		t.Fatalf("%.2f calls per request with 10%% budgets, want about 1.33", got)
	}
}

func TestChainStillMasksTransientFailures(t *testing.T) {
	// The fixes keep the benefit: a bottom that fails every other call is
	// hidden by the one layer that retries.
	for name, layers := range map[string][]Layer{
		"retry only at the top": layersOf([]int{3, 1, 1}, false, nil),
		"push-back":             layersOf([]int{3, 3, 3}, true, nil),
	} {
		n := 0
		flaky := func() Attempt {
			n++
			if n%2 == 1 {
				return Attempt{Status: 503}
			}
			return Attempt{Status: 200}
		}
		for i := 0; i < 10; i++ {
			if a := CallChain(context.Background(), layers, flaky); a.Status != 200 {
				t.Fatalf("%s: request %d failed", name, i)
			}
		}
	}
}

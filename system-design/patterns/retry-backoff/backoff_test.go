// Unit tests for backoff.go: exact delays of the deterministic policies,
// bounds of the jittered ones, and overflow safety.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"testing"
	"time"
)

const ms = time.Millisecond

func delays(b Backoff, n int, seed uint64) []time.Duration {
	rng := NewRand(seed)
	var out []time.Duration
	prev := time.Duration(0)
	for i := 1; i <= n; i++ {
		d := b.Delay(i, prev, rng)
		out = append(out, d)
		prev = d
	}
	return out
}

func TestDeterministicPolicies(t *testing.T) {
	cases := []struct {
		b    Backoff
		want []time.Duration
	}{
		{Immediate{}, []time.Duration{0, 0, 0, 0}},
		{Fixed{D: 100 * ms}, []time.Duration{100 * ms, 100 * ms, 100 * ms, 100 * ms}},
		{Exponential{Base: 100 * ms}, []time.Duration{100 * ms, 200 * ms, 400 * ms, 800 * ms}},
		{Exponential{Base: 100 * ms, Multiplier: 3}, []time.Duration{100 * ms, 300 * ms, 900 * ms, 2700 * ms}},
		{Capped{Base: 100 * ms, Cap: 300 * ms}, []time.Duration{100 * ms, 200 * ms, 300 * ms, 300 * ms}},
	}
	for _, c := range cases {
		got := delays(c.b, 4, 1)
		for i := range got {
			if got[i] != c.want[i] {
				t.Fatalf("%s: got %v want %v", c.b.Name(), got, c.want)
			}
		}
	}
}

func TestExponentialNeverOverflows(t *testing.T) {
	for _, n := range []int{30, 63, 64, 200, 10000} {
		if d := (Exponential{Base: time.Second}).Delay(n, 0, nil); d <= 0 {
			t.Fatalf("n=%d gave %v", n, d)
		}
		if d := (Capped{Base: time.Second, Cap: time.Minute}).Delay(n, 0, nil); d != time.Minute {
			t.Fatalf("capped n=%d gave %v", n, d)
		}
	}
}

func TestFullJitterStaysUnderTheCeilingAndAveragesHalf(t *testing.T) {
	b := FullJitter{Base: 100 * ms, Cap: time.Second}
	rng := NewRand(3)
	var sum time.Duration
	for i := 0; i < 20000; i++ {
		d := b.Delay(4, 0, rng) // ceiling 800 ms
		if d < 0 || d > 800*ms {
			t.Fatalf("out of range: %v", d)
		}
		sum += d
	}
	mean := sum / 20000
	if mean < 380*ms || mean > 420*ms {
		t.Fatalf("mean %v, want about 400 ms", mean)
	}
}

func TestEqualJitterKeepsAtLeastHalf(t *testing.T) {
	b := EqualJitter{Base: 100 * ms, Cap: time.Second}
	rng := NewRand(4)
	for i := 0; i < 10000; i++ {
		if d := b.Delay(4, 0, rng); d < 400*ms || d > 800*ms {
			t.Fatalf("out of [400, 800] ms: %v", d)
		}
	}
}

func TestDecorrelatedJitterBounds(t *testing.T) {
	b := DecorrelatedJitter{Base: 100 * ms, Cap: 2 * time.Second}
	rng := NewRand(5)
	prev := time.Duration(0)
	for i := 1; i <= 5000; i++ {
		d := b.Delay(i, prev, rng)
		lo, hi := 100*ms, 3*prev
		if prev < 100*ms {
			hi = 300 * ms
		}
		if hi > 2*time.Second {
			hi = 2 * time.Second
		}
		if d < lo || d > hi {
			t.Fatalf("retry %d: %v not in [%v, %v]", i, d, lo, hi)
		}
		prev = d
	}
}

func TestJitterIsRepeatableWithASeed(t *testing.T) {
	for _, b := range []Backoff{FullJitter{100 * ms, time.Second}, EqualJitter{100 * ms, time.Second}, DecorrelatedJitter{100 * ms, time.Second}} {
		a, c := delays(b, 8, 9), delays(b, 8, 9)
		for i := range a {
			if a[i] != c[i] {
				t.Fatalf("%s not repeatable", b.Name())
			}
		}
	}
}

func TestBackoffByName(t *testing.T) {
	for _, name := range []string{"immediate", "fixed", "exponential", "capped", "full-jitter", "equal-jitter", "decorrelated-jitter"} {
		b, ok := BackoffByName(name, 10*ms, time.Second)
		if !ok || b.Name() != name {
			t.Fatalf("%s: %v %v", name, b, ok)
		}
	}
	if _, ok := BackoffByName("random", ms, ms); ok {
		t.Fatal("unknown name accepted")
	}
}

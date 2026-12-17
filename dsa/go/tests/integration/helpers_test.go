//go:build integration

// Integration tests: helpers.
//
// Author: Animesh Kumar Dubey

package integration

import "math/rand"

// Shared helpers for the integration suite. Every file in this folder is in
// the same Go package, so top-level names must be unique across files: keep
// helpers that only one scenario needs inside that scenario's file, and give
// them a name that says which scenario they belong to.

// randomInts returns n values in [0, span) from a generator seeded with seed,
// so a failure is reproducible.
func randomInts(seed int64, n, span int) []int {
	rng := rand.New(rand.NewSource(seed))
	out := make([]int, n)
	for i := range out {
		out[i] = rng.Intn(span)
	}
	return out
}

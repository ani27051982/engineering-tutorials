// Unit tests for the load-balancing package: helpers.
//
// Author: Animesh Kumar Dubey

package lb

import "testing"

// pool builds n unweighted backends named a, b, c, ...
func pool(n int) []*Backend {
	out := make([]*Backend, n)
	for i := range out {
		out[i] = NewBackend(string(rune('a'+i)), 1)
	}
	return out
}

// picks runs Pick n times and returns the chosen names.
func picks(t *testing.T, s Strategy, n int, key string, alive func(*Backend) bool) []string {
	t.Helper()
	out := make([]string, 0, n)
	for i := 0; i < n; i++ {
		b, err := s.Pick(key, alive)
		if err != nil {
			t.Fatalf("pick %d: %v", i, err)
		}
		out = append(out, b.Name)
	}
	return out
}

func equal(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// except returns an alive predicate that rejects the named backends.
func except(names ...string) func(*Backend) bool {
	dead := map[string]bool{}
	for _, n := range names {
		dead[n] = true
	}
	return func(b *Backend) bool { return !dead[b.Name] }
}

func noneAlive(*Backend) bool { return false }

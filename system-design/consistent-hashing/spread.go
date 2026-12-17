// Locator interface shared by every scheme and a helper that measures how
// evenly a set of keys spreads across nodes.
//
// Author: Animesh Kumar Dubey

package chash

import "sort"

// Locator is anything that maps a key to a node name: a Ring, Rendezvous,
// a Jump table or plain hash mod N. The measurement helpers below take a
// Locator so every scheme is measured the same way.
type Locator interface {
	Get(key string) (string, error)
}

// Spread is how evenly a set of keys landed on the nodes.
type Spread struct {
	// Counts is the number of keys per node.
	Counts map[string]int `json:"counts"`
	// MaxOverMeanPermille is the busiest node's count divided by the mean,
	// in thousandths: 1000 is perfect, 1500 means the busiest node holds
	// 50% more than its fair share. This is the number that sizes a
	// cluster, because the busiest node is the one that falls over first.
	MaxOverMeanPermille int `json:"max_over_mean_permille"`
	// MinOverMeanPermille is the idlest node's count over the mean.
	MinOverMeanPermille int `json:"min_over_mean_permille"`
}

// MeasureSpread places keys with loc over the given nodes and reports the
// spread. Nodes that receive no key still appear with count 0, so a node
// that owns nothing shows up as a 0 minimum rather than disappearing.
func MeasureSpread(loc Locator, nodes []string, keys []string) (Spread, error) {
	s := Spread{Counts: map[string]int{}}
	for _, n := range nodes {
		s.Counts[n] = 0
	}
	for _, k := range keys {
		n, err := loc.Get(k)
		if err != nil {
			return Spread{}, err
		}
		s.Counts[n]++
	}
	if len(s.Counts) == 0 || len(keys) == 0 {
		return s, nil
	}
	maxC, minC := -1, -1
	for _, c := range s.Counts {
		if maxC < 0 || c > maxC {
			maxC = c
		}
		if minC < 0 || c < minC {
			minC = c
		}
	}
	// mean = len(keys)/len(nodes); multiply first to stay in integers.
	s.MaxOverMeanPermille = maxC * 1000 * len(s.Counts) / len(keys)
	s.MinOverMeanPermille = minC * 1000 * len(s.Counts) / len(keys)
	return s, nil
}

// SortedNames returns the keys of a count map in order (handy for stable
// output in tests and golden files).
func SortedNames(m map[string]int) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// Naive hash mod N locator and helpers that measure how many keys move between
// nodes after a membership change.
//
// Author: Animesh Kumar Dubey

package chash

// ModN is the naive scheme every other file in this package improves on:
// node = nodes[Hash32(key) % len(nodes)].
//
// It is perfectly even and needs no state beyond the node list, but when
// the list changes length almost every key changes node: going from N to
// N+1 nodes keeps a key in place only when h % N == h % (N+1), which is
// about 1 key in N+1. For a cache that means a near total miss storm; for
// a database it means moving almost all the data.
type ModN struct {
	nodes []string
}

// NewModN returns hash mod N over nodes, in the given order. The order
// matters: it is the bucket numbering.
func NewModN(nodes ...string) *ModN {
	return &ModN{nodes: append([]string(nil), nodes...)}
}

// Get implements Locator.
func (m *ModN) Get(key string) (string, error) {
	if len(m.nodes) == 0 {
		return "", ErrEmptyRing
	}
	return m.nodes[Hash32(key)%uint32(len(m.nodes))], nil
}

// Movement compares where keys lived before and after a membership change.
type Movement struct {
	// Keys is the number of keys compared.
	Keys int `json:"keys"`
	// Moved is how many keys changed node.
	Moved int `json:"moved"`
	// MovedPermille is Moved / Keys in thousandths.
	MovedPermille int `json:"moved_permille"`
	// BetweenSurvivors counts keys that moved from one node that exists in
	// both layouts to another that also exists in both. Consistent schemes
	// keep this at 0: a key only moves to a new node or off a removed one.
	// Hash mod N moves most keys this way, which is pure wasted transfer.
	BetweenSurvivors int `json:"between_survivors"`
}

// Assign returns the owner of every key under loc.
func Assign(loc Locator, keys []string) ([]string, error) {
	out := make([]string, len(keys))
	for i, k := range keys {
		n, err := loc.Get(k)
		if err != nil {
			return nil, err
		}
		out[i] = n
	}
	return out, nil
}

// CompareAssignments counts moved keys between two assignments of the same
// keys. survivors is the set of nodes present both before and after.
func CompareAssignments(before, after []string, survivors map[string]bool) Movement {
	m := Movement{Keys: len(before)}
	for i := range before {
		if before[i] == after[i] {
			continue
		}
		m.Moved++
		if survivors[before[i]] && survivors[after[i]] {
			m.BetweenSurvivors++
		}
	}
	if m.Keys > 0 {
		m.MovedPermille = m.Moved * 1000 / m.Keys
	}
	return m
}

// MeasureMovement assigns keys with before and after and compares them.
func MeasureMovement(before, after Locator, survivors []string, keys []string) (Movement, error) {
	a, err := Assign(before, keys)
	if err != nil {
		return Movement{}, err
	}
	b, err := Assign(after, keys)
	if err != nil {
		return Movement{}, err
	}
	set := map[string]bool{}
	for _, s := range survivors {
		set[s] = true
	}
	return CompareAssignments(a, b, set), nil
}

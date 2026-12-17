//go:build integration

// Integration tests: datastructures hashtable map.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"sort"
	"testing"

	"tutorials/dsa/datastructures/hashtable"
)

// TestDSHashTablesAgreeWithBuiltinMap: both hash tables must answer every
// operation like Go's built-in map on seeded random puts, gets and removes
// (including negative and colliding keys), and their capacities must agree
// because they share the resize policy.
func TestDSHashTablesAgreeWithBuiltinMap(t *testing.T) {
	rng := rand.New(rand.NewSource(51))
	chaining := hashtable.NewChaining()
	probing := hashtable.NewLinearProbing()
	model := map[int]int{}
	for step := 0; step < 20000; step++ {
		k := (rng.Intn(300) - 150) * (1 + rng.Intn(2)*7) // many multiples of 8 collide
		switch rng.Intn(4) {
		case 0, 1:
			v := rng.Int()
			_, existed := model[k]
			if chaining.Put(k, v) == existed || probing.Put(k, v) == existed {
				t.Fatalf("step %d: Put(%d) disagrees with the map", step, k)
			}
			model[k] = v
		case 2:
			_, existed := model[k]
			if chaining.Remove(k) != existed || probing.Remove(k) != existed {
				t.Fatalf("step %d: Remove(%d) disagrees with the map", step, k)
			}
			delete(model, k)
		default:
			want, existed := model[k]
			v1, e1 := chaining.Get(k)
			v2, e2 := probing.Get(k)
			if (e1 == nil) != existed || (e2 == nil) != existed || (existed && (v1 != want || v2 != want)) {
				t.Fatalf("step %d: Get(%d) = %d/%v and %d/%v, map %d/%v", step, k, v1, e1, v2, e2, want, existed)
			}
		}
		if chaining.Size() != len(model) || probing.Size() != len(model) || chaining.Capacity() != probing.Capacity() {
			t.Fatalf("step %d: sizes %d/%d capacities %d/%d, map %d", step, chaining.Size(), probing.Size(), chaining.Capacity(), probing.Capacity(), len(model))
		}
	}
	keys := make([]int, 0, len(model))
	for k := range model {
		keys = append(keys, k)
	}
	sort.Ints(keys)
	if !slices.Equal(chaining.Keys(), keys) || !slices.Equal(probing.Keys(), keys) {
		t.Fatal("Keys differ from the map's sorted keys")
	}
	if !slices.Equal(chaining.Items(), probing.Items()) {
		t.Fatal("Items differ between the tables")
	}
}

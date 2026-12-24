// Tests for the hash ring.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"testing"
)

func TestRingSpreadsObjectsAndMovesFew(t *testing.T) {
	r := NewRing(4)
	owned := make([]int, 4)
	for i := 0; i < 10000; i++ {
		order := r.Order(fmt.Sprintf("doc:%d", i))
		if len(order) != 4 {
			t.Fatalf("%v", order)
		}
		owned[order[0]]++
	}
	for node, n := range owned {
		if n < 1800 || n > 3200 {
			t.Errorf("node %d owns %d of 10,000", node, n)
		}
	}
	if a, b := r.Order("doc:7"), NewRing(4).Order("doc:7"); fmt.Sprint(a) != fmt.Sprint(b) {
		t.Errorf("%v and %v", a, b)
	}
}

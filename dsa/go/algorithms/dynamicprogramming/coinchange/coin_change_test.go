// Unit tests for coin_change.go in the coinchange package.
//
// Author: Animesh Kumar Dubey

package coinchange

import "testing"

func TestCoinChange(t *testing.T) {
	cases := []struct {
		coins  []int
		amount int
		want   int
	}{
		{[]int{1, 2, 5}, 11, 3},
		{[]int{2}, 3, -1},
		{[]int{1}, 0, 0},
		{[]int{1, 3, 4}, 6, 2}, // greedy (4+1+1) would say 3
		{[]int{}, 5, -1},
		{[]int{0, -2, 3}, 6, 2}, // non-positive coins ignored
		{[]int{1}, -1, -1},
	}
	for _, c := range cases {
		if got := CoinChange(c.coins, c.amount); got != c.want {
			t.Errorf("CoinChange(%v, %d) = %d, want %d", c.coins, c.amount, got, c.want)
		}
	}
}

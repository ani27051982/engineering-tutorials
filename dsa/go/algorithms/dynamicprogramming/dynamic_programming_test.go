package dynamicprogramming

import (
	"errors"
	"testing"
)

func TestFibonacciBothVariantsAgree(t *testing.T) {
	known := map[int]int64{0: 0, 1: 1, 2: 1, 10: 55, 30: 832040, 70: 190392490709135, 92: 7540113804746346429}
	for n, want := range known {
		memo, err1 := FibonacciMemo(n)
		bottom, err2 := FibonacciBottomUp(n)
		if err1 != nil || err2 != nil || memo != want || bottom != want {
			t.Errorf("F(%d): memo=%d (%v) bottom-up=%d (%v), want %d", n, memo, err1, bottom, err2, want)
		}
	}
}

func TestFibonacciErrors(t *testing.T) {
	for _, fib := range []func(int) (int64, error){FibonacciMemo, FibonacciBottomUp} {
		if _, err := fib(-1); !errors.Is(err, ErrNegativeInput) {
			t.Errorf("fib(-1) error = %v", err)
		}
		if _, err := fib(MaxFibonacci + 1); !errors.Is(err, ErrOverflow) {
			t.Errorf("fib(93) error = %v", err)
		}
	}
}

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

func TestLCS(t *testing.T) {
	cases := []struct {
		a, b string
		want int
	}{
		{"abcde", "ace", 3}, {"abc", "def", 0}, {"", "abc", 0},
		{"AGGTAB", "GXTXAYB", 4}, {"same", "same", 4},
		{"héllo", "hello", 4}, // runes, not bytes: é is one element
	}
	for _, c := range cases {
		if got := LCS(c.a, c.b); got != c.want {
			t.Errorf("LCS(%q, %q) = %d, want %d", c.a, c.b, got, c.want)
		}
	}
}

func TestKnapsack(t *testing.T) {
	cases := []struct {
		weights, values []int
		capacity, want  int
	}{
		{[]int{1, 3, 4, 5}, []int{1, 4, 5, 7}, 7, 9},
		{[]int{10, 20, 30}, []int{60, 100, 120}, 50, 220},
		{[]int{5}, []int{10}, 4, 0},
		{[]int{}, []int{}, 10, 0},
		{[]int{2, 2, 2}, []int{3, 3, 3}, 6, 9},
		{[]int{3}, []int{5}, 9, 5}, // 0/1: the item cannot be taken three times
	}
	for _, c := range cases {
		got, err := Knapsack(c.weights, c.values, c.capacity)
		if err != nil || got != c.want {
			t.Errorf("Knapsack(%v, %v, %d) = %d, %v; want %d", c.weights, c.values, c.capacity, got, err, c.want)
		}
	}
}

func TestKnapsackErrors(t *testing.T) {
	if _, err := Knapsack([]int{1}, []int{}, 5); !errors.Is(err, ErrLengthMismatch) {
		t.Errorf("mismatch error = %v", err)
	}
	if _, err := Knapsack([]int{1}, []int{1}, -1); !errors.Is(err, ErrNegativeInput) {
		t.Errorf("negative capacity error = %v", err)
	}
	if _, err := Knapsack([]int{-1}, []int{1}, 3); !errors.Is(err, ErrNegativeInput) {
		t.Errorf("negative weight error = %v", err)
	}
}

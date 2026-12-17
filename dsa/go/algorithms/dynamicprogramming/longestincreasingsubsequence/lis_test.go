// Unit tests for lis.go in the longestincreasingsubsequence package.
//
// Author: Animesh Kumar Dubey

package longestincreasingsubsequence

import (
	"math/rand"
	"slices"
	"testing"
)

func TestLIS(t *testing.T) {
	cases := []struct {
		name   string
		nums   []int
		length int
		seq    []int
	}{
		{"empty", []int{}, 0, []int{}},
		{"nil", nil, 0, []int{}},
		{"single", []int{5}, 1, []int{5}},
		{"all equal is length 1 (strict)", []int{7, 7, 7, 7}, 1, []int{7}},
		{"classic, not the patience answer", []int{10, 9, 2, 5, 3, 7, 101, 18}, 4, []int{2, 5, 7, 101}},
		{"descending", []int{5, 4, 3, 2, 1}, 1, []int{5}},
		{"ascending", []int{1, 2, 3, 4}, 4, []int{1, 2, 3, 4}},
		{"negatives", []int{-3, -1, -2, 0}, 3, []int{-3, -1, 0}},
		{"plateau inside", []int{1, 2, 2, 3}, 3, []int{1, 2, 3}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := LISLength(c.nums); got != c.length {
				t.Errorf("LISLength = %d, want %d", got, c.length)
			}
			got := LISSequence(c.nums)
			if got == nil || !slices.Equal(got, c.seq) {
				t.Errorf("LISSequence = %v, want %v", got, c.seq)
			}
		})
	}
}

// The sequence must be strictly increasing, a real subsequence, and as long
// as LISLength says, on random inputs with many duplicates.
func TestLISSequenceInvariants(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	for trial := 0; trial < 200; trial++ {
		nums := make([]int, rng.Intn(15))
		for i := range nums {
			nums[i] = rng.Intn(6)
		}
		orig := slices.Clone(nums)
		seq := LISSequence(nums)
		if len(seq) != LISLength(nums) {
			t.Fatalf("%v: sequence %v has length %d, LISLength %d", nums, seq, len(seq), LISLength(nums))
		}
		for i := 1; i < len(seq); i++ {
			if seq[i] <= seq[i-1] {
				t.Fatalf("%v: %v is not strictly increasing", nums, seq)
			}
		}
		k := 0 // check it is a subsequence
		for _, x := range nums {
			if k < len(seq) && x == seq[k] {
				k++
			}
		}
		if k != len(seq) {
			t.Fatalf("%v: %v is not a subsequence", nums, seq)
		}
		if !slices.Equal(nums, orig) {
			t.Fatal("input was modified")
		}
	}
}

// Unit tests for three_sum.go in the threesum package.
//
// Author: Animesh Kumar Dubey

package threesum

import (
	"math/rand"
	"reflect"
	"slices"
	"testing"
)

func TestThreeSum(t *testing.T) {
	cases := []struct {
		name   string
		nums   []int
		target int
		want   [][]int
	}{
		{"classic", []int{-1, 0, 1, 2, -1, -4}, 0, [][]int{{-1, -1, 2}, {-1, 0, 1}}},
		{"empty", nil, 0, [][]int{}},
		{"two numbers", []int{1, 2}, 3, [][]int{}},
		{"all zeros", []int{0, 0, 0, 0, 0}, 0, [][]int{{0, 0, 0}}},
		{"non-zero target", []int{1, 2, 3, 4, 5}, 9, [][]int{{1, 3, 5}, {2, 3, 4}}},
		{"many duplicates", []int{-2, 0, 0, 2, 2, -2, 0}, 0, [][]int{{-2, 0, 2}, {0, 0, 0}}},
		{"no solution", []int{1, 1, 1}, 4, [][]int{}},
	}
	for _, c := range cases {
		orig := slices.Clone(c.nums)
		if got := ThreeSum(c.nums, c.target); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s: got %v, want %v", c.name, got, c.want)
		}
		if !slices.Equal(orig, c.nums) {
			t.Errorf("%s: input was modified", c.name)
		}
	}
}

// bruteThreeSum tries every triple of positions and deduplicates.
func bruteThreeSum(nums []int, target int) [][]int {
	seen := map[[3]int]bool{}
	out := [][]int{}
	for i := range nums {
		for j := i + 1; j < len(nums); j++ {
			for k := j + 1; k < len(nums); k++ {
				if nums[i]+nums[j]+nums[k] == target {
					tr := []int{nums[i], nums[j], nums[k]}
					slices.Sort(tr)
					if key := [3]int(tr); !seen[key] {
						seen[key] = true
						out = append(out, tr)
					}
				}
			}
		}
	}
	slices.SortFunc(out, slices.Compare[[]int])
	return out
}

func TestThreeSumMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(13))
	for trial := 0; trial < 300; trial++ {
		nums := make([]int, rng.Intn(15))
		for i := range nums {
			nums[i] = rng.Intn(11) - 5
		}
		target := rng.Intn(7) - 3
		if got, want := ThreeSum(nums, target), bruteThreeSum(nums, target); !reflect.DeepEqual(got, want) {
			t.Fatalf("%v target %d: got %v, want %v", nums, target, got, want)
		}
	}
}

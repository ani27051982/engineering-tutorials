//go:build regression

package regression

import (
	"fmt"
	"slices"
	"testing"

	dp "tutorials/dsa/algorithms/dynamicprogramming"
	"tutorials/dsa/algorithms/graph"
	"tutorials/dsa/algorithms/searching"
	"tutorials/dsa/algorithms/sorting"
	"tutorials/dsa/algorithms/twopointers"
)

func TestFixtureSorting(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string `json:"name"`
			Input    []int  `json:"input"`
			Expected []int  `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "sorting", &f)
	sorters := map[string]func([]int) []int{
		"InsertionSort": sorting.InsertionSort[int],
		"MergeSort":     sorting.MergeSort[int],
		"QuickSort":     sorting.QuickSort[int],
		"HeapSort":      sorting.HeapSort[int],
		"CountingSort":  sorting.CountingSort,
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			// Decoding [] gives an empty slice, but make sure of it so the
			// comparison below is about the algorithm, not the decoder.
			input := append([]int{}, c.Input...)
			original := slices.Clone(input)
			for name, sortFn := range sorters {
				assertJSONEqual(t, name, sortFn(input), c.Expected)
				if !slices.Equal(input, original) {
					t.Fatalf("%s mutated its input", name)
				}
			}
		})
	}
}

func TestFixtureSearching(t *testing.T) {
	var f struct {
		Cases []struct {
			Name         string `json:"name"`
			Array        []int  `json:"array"`
			Target       int    `json:"target"`
			BinarySearch int    `json:"binary_search"`
			LowerBound   int    `json:"lower_bound"`
		} `json:"cases"`
	}
	loadFixture(t, "searching", &f)
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if got := searching.BinarySearch(c.Array, c.Target); got != c.BinarySearch {
				t.Errorf("BinarySearch = %d, want %d", got, c.BinarySearch)
			}
			if got := searching.LowerBound(c.Array, c.Target); got != c.LowerBound {
				t.Errorf("LowerBound = %d, want %d", got, c.LowerBound)
			}
		})
	}
}

// graphCase is the part shared by all three graph fixture sections.
type graphCase struct {
	Name     string  `json:"name"`
	N        int     `json:"n"`
	Directed bool    `json:"directed"`
	Edges    [][]int `json:"edges"`
	Source   int     `json:"source"`
}

// build creates the graph described by a fixture case. An edge is [u, v] or
// [u, v, w]; the two-element form uses AddEdge so its default weight of 1 is
// exercised too.
func (c graphCase) build(t *testing.T, directed bool) *graph.Graph {
	t.Helper()
	g, err := graph.New(c.N, directed)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range c.Edges {
		switch len(e) {
		case 2:
			err = g.AddEdge(e[0], e[1])
		case 3:
			err = g.AddWeightedEdge(e[0], e[1], e[2])
		default:
			err = fmt.Errorf("bad edge %v", e)
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	return g
}

func TestFixtureGraph(t *testing.T) {
	var f struct {
		Traversal []struct {
			graphCase
			BFS []int `json:"bfs"`
			DFS []int `json:"dfs"`
		} `json:"traversal"`
		ShortestPath []struct {
			graphCase
			Distances []int `json:"distances"`
		} `json:"shortest_path"`
		Topological []struct {
			graphCase
			Order []int `json:"order"`
		} `json:"topological"`
	}
	loadFixture(t, "graph", &f)

	for _, c := range f.Traversal {
		t.Run("traversal/"+c.Name, func(t *testing.T) {
			g := c.build(t, c.Directed)
			bfs, err := g.BFS(c.Source)
			if err != nil {
				t.Fatal(err)
			}
			dfs, err := g.DFS(c.Source)
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "BFS", bfs, c.BFS)
			assertJSONEqual(t, "DFS", dfs, c.DFS)
		})
	}
	for _, c := range f.ShortestPath {
		t.Run("shortest_path/"+c.Name, func(t *testing.T) {
			dist, err := c.build(t, c.Directed).Dijkstra(c.Source)
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "Dijkstra", dist, c.Distances)
		})
	}
	for _, c := range f.Topological {
		t.Run("topological/"+c.Name, func(t *testing.T) {
			// Topological fixtures have no "directed" field: they are DAG
			// questions, so the graph is always directed.
			order, err := c.build(t, true).TopologicalSort()
			if err != nil {
				t.Fatal(err)
			}
			assertJSONEqual(t, "TopologicalSort", order, c.Order)
		})
	}
}

func TestFixtureDynamicProgramming(t *testing.T) {
	var f struct {
		Fibonacci []struct {
			N        int   `json:"n"`
			Expected int64 `json:"expected"`
		} `json:"fibonacci"`
		CoinChange []struct {
			Coins    []int `json:"coins"`
			Amount   int   `json:"amount"`
			Expected int   `json:"expected"`
		} `json:"coin_change"`
		LCS []struct {
			A        string `json:"a"`
			B        string `json:"b"`
			Expected int    `json:"expected"`
		} `json:"lcs"`
		Knapsack []struct {
			Weights  []int `json:"weights"`
			Values   []int `json:"values"`
			Capacity int   `json:"capacity"`
			Expected int   `json:"expected"`
		} `json:"knapsack"`
	}
	// Decoding straight into int64 fields keeps fib(70) exact; decoding into
	// `any` would go through float64, which is exact only below 2^53.
	loadFixture(t, "dynamicprogramming", &f)

	for _, c := range f.Fibonacci {
		t.Run(fmt.Sprintf("fibonacci/%d", c.N), func(t *testing.T) {
			memo, err := dp.FibonacciMemo(c.N)
			if err != nil || memo != c.Expected {
				t.Errorf("FibonacciMemo = %d, %v; want %d", memo, err, c.Expected)
			}
			bottom, err := dp.FibonacciBottomUp(c.N)
			if err != nil || bottom != c.Expected {
				t.Errorf("FibonacciBottomUp = %d, %v; want %d", bottom, err, c.Expected)
			}
		})
	}
	for _, c := range f.CoinChange {
		t.Run(fmt.Sprintf("coin_change/%v/%d", c.Coins, c.Amount), func(t *testing.T) {
			if got := dp.CoinChange(c.Coins, c.Amount); got != c.Expected {
				t.Errorf("CoinChange = %d, want %d", got, c.Expected)
			}
		})
	}
	for _, c := range f.LCS {
		t.Run(fmt.Sprintf("lcs/%q/%q", c.A, c.B), func(t *testing.T) {
			if got := dp.LCS(c.A, c.B); got != c.Expected {
				t.Errorf("LCS = %d, want %d", got, c.Expected)
			}
		})
	}
	for _, c := range f.Knapsack {
		t.Run(fmt.Sprintf("knapsack/%v/%d", c.Weights, c.Capacity), func(t *testing.T) {
			got, err := dp.Knapsack(c.Weights, c.Values, c.Capacity)
			if err != nil || got != c.Expected {
				t.Errorf("Knapsack = %d, %v; want %d", got, err, c.Expected)
			}
		})
	}
}

func TestFixtureTwoPointers(t *testing.T) {
	var f struct {
		PairSum []struct {
			Array    []int `json:"array"`
			Target   int   `json:"target"`
			Expected []int `json:"expected"`
		} `json:"pair_sum"`
		RemoveDuplicates []struct {
			Array    []int `json:"array"`
			Expected []int `json:"expected"`
		} `json:"remove_duplicates"`
		IsPalindrome []struct {
			Text     string `json:"text"`
			Expected bool   `json:"expected"`
		} `json:"is_palindrome"`
		MaxArea []struct {
			Heights  []int `json:"heights"`
			Expected int   `json:"expected"`
		} `json:"max_area"`
	}
	loadFixture(t, "twopointers", &f)

	for _, c := range f.PairSum {
		t.Run(fmt.Sprintf("pair_sum/%v/%d", c.Array, c.Target), func(t *testing.T) {
			assertJSONEqual(t, "PairSum", twopointers.PairSum(c.Array, c.Target), c.Expected)
		})
	}
	for _, c := range f.RemoveDuplicates {
		t.Run(fmt.Sprintf("remove_duplicates/%v", c.Array), func(t *testing.T) {
			assertJSONEqual(t, "RemoveDuplicates", twopointers.RemoveDuplicates(c.Array), c.Expected)
		})
	}
	for _, c := range f.IsPalindrome {
		t.Run(fmt.Sprintf("is_palindrome/%q", c.Text), func(t *testing.T) {
			if got := twopointers.IsPalindrome(c.Text); got != c.Expected {
				t.Errorf("IsPalindrome = %v, want %v", got, c.Expected)
			}
		})
	}
	for _, c := range f.MaxArea {
		t.Run(fmt.Sprintf("max_area/%v", c.Heights), func(t *testing.T) {
			if got := twopointers.MaxArea(c.Heights); got != c.Expected {
				t.Errorf("MaxArea = %d, want %d", got, c.Expected)
			}
		})
	}
}

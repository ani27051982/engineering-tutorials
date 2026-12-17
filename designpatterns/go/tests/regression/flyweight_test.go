//go:build regression

// Regression tests: flyweight.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/designpatterns/structural/flyweight"
)

func TestFixtureFlyweight(t *testing.T) {
	var fx struct {
		CoordinateBytes int              `json:"coordinate_bytes"`
		ReferenceBytes  int              `json:"reference_bytes"`
		Cases           []gof1ScriptCase `json:"cases"`
	}
	loadFixture(t, "flyweight", &fx)
	if fx.CoordinateBytes != flyweight.CoordinateBytes || fx.ReferenceBytes != flyweight.ReferenceBytes {
		t.Fatalf("cost model differs from the fixture: %d %d", fx.CoordinateBytes, fx.ReferenceBytes)
	}
	for _, c := range fx.Cases {
		forest := flyweight.NewForest(nil)
		for i, op := range c.Ops {
			var got any
			switch gof1Str(op, 0) {
			case "plant":
				if _, err := forest.PlantTree(gof1Num(op, 1), gof1Num(op, 2), gof1Str(op, 3), gof1Str(op, 4), gof1Str(op, 5)); err != nil {
					got = errorMarker
				}
			case "tree_count":
				got = forest.TreeCount()
			case "type_count":
				got = forest.TypeCount()
			case "draw":
				got = forest.Draw()
			case "memory":
				m := forest.MemoryEstimate()
				got = []int{m.WithFlyweight, m.WithoutFlyweight, m.Saved}
			default:
				t.Fatalf("unknown op %v", op)
			}
			checkResult(t, c, i, got)
		}
	}
}

// Bug: a cache key built as name+color+texture merged ("ab","c","d") and
// ("a","bc","d") into one TreeType.
func TestRegressionFlyweightKeyKeepsFieldsApart(t *testing.T) {
	f := flyweight.NewTreeFactory()
	a, _ := f.GetTreeType("ab", "c", "d")
	b, _ := f.GetTreeType("a", "bc", "d")
	if a == b || f.TypeCount() != 2 {
		t.Fatal("two different types were merged")
	}
}

// Bug: creating and caching the TreeType before validating left a type with
// a blank field in the cache after the plant was rejected.
func TestRegressionFlyweightRejectedPlantLeavesNoType(t *testing.T) {
	forest := flyweight.NewForest(nil)
	if _, err := forest.PlantTree(0, 0, "Oak", "green", " "); err == nil {
		t.Fatal("blank texture accepted")
	}
	if forest.TypeCount() != 0 || forest.MemoryEstimate().WithFlyweight != 0 {
		t.Fatalf("types=%d", forest.TypeCount())
	}
}

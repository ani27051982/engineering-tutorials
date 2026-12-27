// Unit tests for flyweight.go in the flyweight package.
//
// Author: Animesh Kumar Dubey

package flyweight_test

import (
	"errors"
	"reflect"
	"sync"
	"testing"

	"tutorials/designpatterns/structural/flyweight"
)

func TestFactoryReturnsTheSameType(t *testing.T) {
	f := flyweight.NewTreeFactory()
	a, _ := f.GetTreeType("Oak", "green", "rough")
	b, _ := f.GetTreeType("Oak", "green", "rough")
	c, _ := f.GetTreeType("Oak", "green", "smooth")
	if a != b || a == c || f.TypeCount() != 2 {
		t.Fatalf("same=%v different=%v count=%d", a == b, a != c, f.TypeCount())
	}
	if a.Name() != "Oak" || a.Color() != "green" || a.Texture() != "rough" || a.IntrinsicBytes() != 13 {
		t.Fatalf("fields %q %q %q %d", a.Name(), a.Color(), a.Texture(), a.IntrinsicBytes())
	}
}

func TestFieldsAreNeverRunTogether(t *testing.T) {
	f := flyweight.NewTreeFactory()
	a, _ := f.GetTreeType("ab", "c", "d")
	b, _ := f.GetTreeType("a", "bc", "d")
	if a == b || f.TypeCount() != 2 {
		t.Fatal("different fields shared one type")
	}
}

func TestBlankFieldsCreateNothing(t *testing.T) {
	forest := flyweight.NewForest(nil)
	bad := [][3]string{{"", "green", "rough"}, {"Oak", "  ", "rough"}, {"Oak", "green", "\t"}}
	for _, b := range bad {
		if _, err := forest.PlantTree(0, 0, b[0], b[1], b[2]); !errors.Is(err, flyweight.ErrBlankField) {
			t.Errorf("%q: %v", b, err)
		}
	}
	if forest.TreeCount() != 0 || forest.TypeCount() != 0 {
		t.Fatalf("trees=%d types=%d", forest.TreeCount(), forest.TypeCount())
	}
}

func TestTreesKeepOnlyExtrinsicState(t *testing.T) {
	forest := flyweight.NewForest(nil)
	a, _ := forest.PlantTree(1, 2, "Oak", "green", "rough")
	b, _ := forest.PlantTree(-3, 0, "Oak", "green", "rough")
	if a.Type() != b.Type() || a.X() != 1 || b.Y() != 0 {
		t.Fatal("trees must share the type and keep their own position")
	}
	want := []string{"Oak [green, rough] at (1, 2)", "Oak [green, rough] at (-3, 0)"}
	if got := forest.Draw(); !reflect.DeepEqual(got, want) {
		t.Fatalf("draw %q", got)
	}
}

func TestMemoryEstimate(t *testing.T) {
	forest := flyweight.NewForest(nil)
	forest.PlantTree(0, 0, "Oak", "green", "rough")
	if got := forest.MemoryEstimate(); got != (flyweight.MemoryEstimate{WithFlyweight: 37, WithoutFlyweight: 29, Saved: -8}) {
		t.Fatalf("one tree: %+v", got)
	}
	for i := 1; i < 5; i++ {
		forest.PlantTree(i, i, "Oak", "green", "rough")
	}
	if got := forest.MemoryEstimate(); got != (flyweight.MemoryEstimate{WithFlyweight: 133, WithoutFlyweight: 145, Saved: 12}) {
		t.Fatalf("five trees: %+v", got)
	}
}

func TestForestsCanShareAFactory(t *testing.T) {
	factory := flyweight.NewTreeFactory()
	north, south := flyweight.NewForest(factory), flyweight.NewForest(factory)
	a, _ := north.PlantTree(0, 0, "Pine", "green", "needles")
	b, _ := south.PlantTree(5, 5, "Pine", "green", "needles")
	if a.Type() != b.Type() || north.TypeCount() != 1 || south.Factory() != factory {
		t.Fatal("shared factory must share types")
	}
}

func TestFactoryIsSafeForConcurrentUse(t *testing.T) {
	f := flyweight.NewTreeFactory()
	var wg sync.WaitGroup
	got := make([]*flyweight.TreeType, 8)
	for i := range got {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			got[i], _ = f.GetTreeType("Oak", "green", "rough")
		}(i)
	}
	wg.Wait()
	for _, tt := range got[1:] {
		if tt != got[0] {
			t.Fatal("concurrent callers got different types")
		}
	}
	if f.TypeCount() != 1 {
		t.Fatalf("count = %d", f.TypeCount())
	}
	f.Types()[0] = nil // a copy: the factory keeps its own list
	if f.Types()[0] != got[0] {
		t.Fatal("Types handed out the factory's own list")
	}
}

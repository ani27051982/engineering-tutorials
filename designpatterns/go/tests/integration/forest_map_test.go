//go:build integration

// Integration tests: forest map.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"fmt"
	"reflect"
	"testing"

	"tutorials/designpatterns/structural/composite"
	"tutorials/designpatterns/structural/flyweight"
)

// exportRegion turns a forest into a directory with one file per tree, sized
// by the length of its drawn line.
func exportRegion(t *testing.T, name string, forest *flyweight.Forest) *composite.Directory {
	t.Helper()
	region, _ := composite.NewDirectory(name)
	for i, line := range forest.Draw() {
		f, err := composite.NewFile(fmt.Sprintf("tree-%d.txt", i), int64(len(line)))
		if err != nil {
			t.Fatal(err)
		}
		if err := region.Add(f); err != nil {
			t.Fatal(err)
		}
	}
	return region
}

// TestForestMapSharesTypesAcrossRegions combines Flyweight and Composite: two
// regions are forests sharing one TreeFactory, so a type used in both exists
// once, and the map is exported as a file tree.
func TestForestMapSharesTypesAcrossRegions(t *testing.T) {
	factory := flyweight.NewTreeFactory()
	north, south := flyweight.NewForest(factory), flyweight.NewForest(factory)
	for x := range 3 {
		north.PlantTree(x, 0, "Pine", "green", "needles")
	}
	southPine, _ := south.PlantTree(0, 9, "Pine", "green", "needles")
	south.PlantTree(1, 9, "Birch", "white", "papery")

	if factory.TypeCount() != 2 { // five trees, two shared types
		t.Fatalf("types = %d", factory.TypeCount())
	}
	if factory.Types()[0] != southPine.Type() {
		t.Fatal("the pine type must be shared by both regions")
	}

	world, _ := composite.NewDirectory("world")
	world.Add(exportRegion(t, "north", north))
	world.Add(exportRegion(t, "south", south))
	total := 0
	for _, l := range append(north.Draw(), south.Draw()...) {
		total += len(l)
	}
	if world.Size() != int64(total) || world.FileCount() != 5 {
		t.Fatalf("size %d (want %d), files %d", world.Size(), total, world.FileCount())
	}
	if got := world.Listing()[:2]; !reflect.DeepEqual(got, []string{"world/ (155 B)", "  north/ (93 B)"}) {
		t.Fatalf("listing %q", got)
	}
	found := world.FindByExtension("txt")
	if found[len(found)-1] != "world/south/tree-1.txt" {
		t.Fatalf("found %q", found)
	}
}

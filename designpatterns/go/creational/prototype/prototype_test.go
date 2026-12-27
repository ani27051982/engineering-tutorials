// Unit tests for prototype.go in the prototype package.
//
// Author: Animesh Kumar Dubey

package prototype_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/creational/prototype"
)

func sample() *prototype.Document {
	d := &prototype.Document{
		Title:    "Incident report",
		Tags:     []string{"ops", "draft"},
		Metadata: map[string]string{"owner": "sre"},
	}
	d.AddSection("Summary", "What happened.")
	d.AddSection("Timeline", "09:00 alert", "09:05 ack")
	return d
}

func TestCloneIsEqual(t *testing.T) {
	orig := sample()
	if c := orig.Clone(); !reflect.DeepEqual(orig, c) {
		t.Fatalf("clone differs:\n%#v\n%#v", orig, c)
	}
}

func TestMutatingCloneLeavesOriginalUntouched(t *testing.T) {
	orig := sample()
	want := sample()
	c := orig.Clone()

	c.Title = "Changed"
	c.Tags[0] = "CHANGED"
	c.Tags = append(c.Tags, "extra")
	c.Metadata["owner"] = "someone else"
	c.Sections[0].Heading = "CHANGED"
	c.Sections[1].Paragraphs[0] = "CHANGED"
	c.AddSection("New")

	if !reflect.DeepEqual(orig, want) {
		t.Fatalf("original was modified through the clone:\n%#v", orig)
	}
}

// shallowCopy is the bug Clone avoids; the test documents why it is wrong.
func shallowCopy(d *prototype.Document) *prototype.Document {
	c := *d
	return &c
}

func TestShallowCopyWouldShareState(t *testing.T) {
	orig := sample()
	c := shallowCopy(orig)
	c.Sections[0].Heading = "oops"
	if orig.Sections[0].Heading != "oops" {
		t.Fatal("expected the shallow copy to share sections (that is the bug)")
	}
}

func TestCloneNilAndEmpty(t *testing.T) {
	var d *prototype.Document
	if d.Clone() != nil {
		t.Fatal("nil clone should be nil")
	}
	empty := &prototype.Document{}
	if c := empty.Clone(); !reflect.DeepEqual(empty, c) {
		t.Fatalf("empty clone = %#v", c)
	}
}

func TestCloneKeepsEmptySlicesEmptyNotNil(t *testing.T) {
	// encoding/json writes a nil slice as null and an empty one as [].
	orig := &prototype.Document{Tags: []string{}, Sections: []*prototype.Section{{Paragraphs: []string{}}}}
	if c := orig.Clone(); !reflect.DeepEqual(orig, c) {
		t.Fatalf("clone = %#v", c)
	}
}

func TestAddSectionCopiesTheCallersSlice(t *testing.T) {
	paragraphs := []string{"first"}
	d := &prototype.Document{}
	d.AddSection("Intro", paragraphs...)
	paragraphs[0] = "edited by the caller"
	if got := d.Sections[0].Paragraphs[0]; got != "first" {
		t.Fatalf("paragraph = %q", got)
	}
}

func TestRegistry(t *testing.T) {
	r := prototype.NewRegistry()
	tmpl := sample()
	r.Register("incident", tmpl)
	tmpl.Title = "edited after registering" // must not affect the registry

	a, err := r.Create("incident")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := r.Create("incident")
	if a == b || a.Sections[0] == b.Sections[0] {
		t.Fatal("registry returned shared objects")
	}
	if a.Title != "Incident report" {
		t.Fatalf("title = %q", a.Title)
	}
	a.Tags[0] = "mutated"
	if c, _ := r.Create("incident"); c.Tags[0] != "ops" {
		t.Fatal("mutating a product changed the stored prototype")
	}
	if _, err := r.Create("nope"); !errors.Is(err, prototype.ErrUnknownPrototype) {
		t.Fatalf("err = %v", err)
	}
	if got := r.Names(); !reflect.DeepEqual(got, []string{"incident"}) {
		t.Fatalf("Names = %v", got)
	}
}

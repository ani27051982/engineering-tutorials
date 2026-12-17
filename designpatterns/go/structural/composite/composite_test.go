// Unit tests for composite.go in the composite package.
//
// Author: Animesh Kumar Dubey

package composite_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/structural/composite"
)

func dir(t *testing.T, name string) *composite.Directory {
	t.Helper()
	d, err := composite.NewDirectory(name)
	if err != nil {
		t.Fatal(err)
	}
	return d
}

func file(t *testing.T, name string, size int64) *composite.File {
	t.Helper()
	f, err := composite.NewFile(name, size)
	if err != nil {
		t.Fatal(err)
	}
	return f
}

func add(t *testing.T, parent, child composite.Node) {
	t.Helper()
	if err := parent.Add(child); err != nil {
		t.Fatal(err)
	}
}

func TestSizesAndCountsRollUp(t *testing.T) {
	root, docs, empty := dir(t, "root"), dir(t, "docs"), dir(t, "empty")
	add(t, docs, file(t, "a.txt", 40))
	add(t, docs, file(t, "b.md", 60))
	add(t, root, docs)
	add(t, root, file(t, "c.txt", 5))
	add(t, root, empty)
	if root.Size() != 105 || docs.Size() != 100 || empty.Size() != 0 {
		t.Fatalf("sizes %d %d %d", root.Size(), docs.Size(), empty.Size())
	}
	if root.FileCount() != 3 || empty.FileCount() != 0 {
		t.Fatalf("counts %d %d", root.FileCount(), empty.FileCount())
	}
}

func TestLeafAndCompositeShareTheInterface(t *testing.T) {
	nodes := []composite.Node{file(t, "a.txt", 3), dir(t, "d")}
	if nodes[0].IsDirectory() || !nodes[1].IsDirectory() {
		t.Fatal("IsDirectory")
	}
	if got := nodes[0].Listing(); !reflect.DeepEqual(got, []string{"a.txt (3 B)"}) {
		t.Fatalf("file listing %v", got)
	}
	if got := nodes[1].Listing(); !reflect.DeepEqual(got, []string{"d/ (0 B)"}) {
		t.Fatalf("dir listing %v", got)
	}
}

func TestListingSortedOrdinallyAndIndented(t *testing.T) {
	project, src, build := dir(t, "project"), dir(t, "src"), dir(t, "Build")
	add(t, src, file(t, "util.go", 30))
	add(t, src, file(t, "main.go", 120))
	add(t, build, file(t, "app.bin", 2048))
	add(t, project, src)
	add(t, project, file(t, "README", 7))
	add(t, project, build)
	want := []string{"project/ (2205 B)", "  Build/ (2048 B)", "    app.bin (2048 B)", "  README (7 B)",
		"  src/ (150 B)", "    main.go (120 B)", "    util.go (30 B)"}
	if got := project.Listing(); !reflect.DeepEqual(got, want) {
		t.Fatalf("listing\n got %q\nwant %q", got, want)
	}
	names := []string{}
	for _, c := range project.Children() {
		names = append(names, c.Name())
	}
	if !reflect.DeepEqual(names, []string{"Build", "README", "src"}) {
		t.Fatalf("children %v", names)
	}
}

func TestFindByExtensionUsesTheLastDot(t *testing.T) {
	home, notes := dir(t, "home"), dir(t, "notes")
	add(t, notes, file(t, "todo.txt", 1))
	add(t, notes, file(t, "notes.txt.bak", 2))
	add(t, home, notes)
	add(t, home, file(t, "archive.tar.gz", 3))
	add(t, home, file(t, ".txt", 4))
	add(t, home, file(t, "Makefile", 5))
	cases := map[string][]string{
		"txt": {"home/notes/todo.txt"},
		"gz":  {"home/archive.tar.gz"},
		"tar": {},
		"TXT": {},
	}
	for ext, want := range cases {
		if got := home.FindByExtension(ext); !reflect.DeepEqual(got, want) {
			t.Errorf("%s: %q want %q", ext, got, want)
		}
	}
	f := file(t, "plan.txt", 1)
	if got := f.FindByExtension("txt"); !reflect.DeepEqual(got, []string{"plan.txt"}) {
		t.Fatalf("file search %v", got)
	}
}

func TestInvalidNodes(t *testing.T) {
	for _, name := range []string{"", "   ", "a/b"} {
		if _, err := composite.NewFile(name, 1); !errors.Is(err, composite.ErrInvalidName) {
			t.Errorf("file %q: %v", name, err)
		}
		if _, err := composite.NewDirectory(name); !errors.Is(err, composite.ErrInvalidName) {
			t.Errorf("dir %q: %v", name, err)
		}
	}
	if _, err := composite.NewFile("x", -1); !errors.Is(err, composite.ErrNegativeSize) {
		t.Fatalf("negative: %v", err)
	}
	if f, err := composite.NewFile("zero", 0); err != nil || f.Size() != 0 {
		t.Fatalf("zero: %v", err)
	}
}

func TestAddToFileFails(t *testing.T) {
	f := file(t, "a.txt", 1)
	if err := f.Add(file(t, "b.txt", 2)); !errors.Is(err, composite.ErrNotADirectory) {
		t.Fatalf("err = %v", err)
	}
}

func TestDirectoryCannotContainItself(t *testing.T) {
	a, b, c := dir(t, "a"), dir(t, "b"), dir(t, "c")
	if err := a.Add(a); !errors.Is(err, composite.ErrCycle) {
		t.Fatalf("a into a: %v", err)
	}
	add(t, a, b)
	add(t, b, c)
	if err := c.Add(a); !errors.Is(err, composite.ErrCycle) {
		t.Fatalf("ancestor into c: %v", err)
	}
	if c.HasParent() != true || a.HasParent() {
		t.Fatal("parents")
	}
	if !a.Contains(c) || c.Contains(a) {
		t.Fatal("contains")
	}
}

func TestOneParentAndUniqueNames(t *testing.T) {
	x, y := dir(t, "x"), dir(t, "y")
	f := file(t, "f.txt", 10)
	add(t, x, f)
	if err := y.Add(f); !errors.Is(err, composite.ErrHasParent) {
		t.Fatalf("second parent: %v", err)
	}
	if err := x.Add(file(t, "f.txt", 99)); !errors.Is(err, composite.ErrDuplicateName) {
		t.Fatalf("duplicate: %v", err)
	}
	if x.Size() != 10 || y.Size() != 0 {
		t.Fatalf("failed adds changed sizes: %d %d", x.Size(), y.Size())
	}
}

func TestChildrenReturnsACopy(t *testing.T) {
	d := dir(t, "d")
	add(t, d, file(t, "a", 1))
	kids := d.Children()
	kids[0] = file(t, "zzz", 500)
	if d.Size() != 1 {
		t.Fatal("changing the returned slice changed the directory")
	}
}

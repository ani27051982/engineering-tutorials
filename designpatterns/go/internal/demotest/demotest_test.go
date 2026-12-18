package demotest

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

func TestCaptureReturnsWhatWasPrinted(t *testing.T) {
	got := Capture(t, func() { fmt.Println("hello"); fmt.Print("world") })
	if got != "hello\nworld" {
		t.Fatalf("Capture = %q", got)
	}
	if os.Stdout == nil {
		t.Fatal("os.Stdout was not restored")
	}
}

func TestDiffNamesTheFirstDifferentLine(t *testing.T) {
	cases := []struct{ want, got, out string }{
		{"a\nb\nc", "a\nx\nc", "line 2:\n  want: b\n  got:  x"},
		{"a", "a\nextra", "line 2:\n  want: \n  got:  extra"},
		{"a\nmissing", "a", "line 2:\n  want: missing\n  got:  "},
		{"same", "same", "(no difference)"},
	}
	for _, c := range cases {
		if d := Diff(c.want, c.got); d != c.out {
			t.Errorf("Diff(%q, %q) = %q, want %q", c.want, c.got, d, c.out)
		}
	}
}

// recorder is a testing.TB that records failures instead of stopping.
type recorder struct {
	testing.TB
	failed bool
	msg    string
}

func (r *recorder) Helper()                   {}
func (r *recorder) Errorf(f string, a ...any) { r.failed, r.msg = true, fmt.Sprintf(f, a...) }
func (r *recorder) Fatalf(f string, a ...any) { r.failed, r.msg = true, fmt.Sprintf(f, a...); panic(r) }
func (r *recorder) Fatal(a ...any)            { r.failed, r.msg = true, fmt.Sprint(a...); panic(r) }

func run(r *recorder, fn func()) {
	defer func() {
		if v := recover(); v != nil && v != r {
			panic(v)
		}
	}()
	fn()
}

func TestCheckComparesWithTheGoldenFile(t *testing.T) {
	dir := t.TempDir()
	saved := GoldenPath
	GoldenPath = filepath.Join(dir, "testdata", "demo.golden")
	defer func() { GoldenPath = saved }()
	demo := func() { fmt.Println("step 1") }

	r := &recorder{TB: t}
	run(r, func() { Check(r, demo) })
	if !r.failed {
		t.Fatal("Check passed without a golden file")
	}

	t.Setenv("UPDATE_GOLDEN", "1")
	r = &recorder{TB: t}
	run(r, func() { Check(r, demo) })
	if r.failed {
		t.Fatalf("Check with UPDATE_GOLDEN failed: %s", r.msg)
	}
	t.Setenv("UPDATE_GOLDEN", "")

	r = &recorder{TB: t}
	run(r, func() { Check(r, demo) })
	if r.failed {
		t.Fatalf("Check failed against the golden file it wrote: %s", r.msg)
	}

	r = &recorder{TB: t}
	run(r, func() { Check(r, func() { fmt.Println("step 2") }) })
	if !r.failed {
		t.Fatal("Check passed although the output changed")
	}

	r = &recorder{TB: t}
	run(r, func() { Check(r, func() {}) })
	if !r.failed {
		t.Fatal("Check passed although the demo printed nothing")
	}
}

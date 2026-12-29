// Unit tests for the test helpers themselves.
//
// Author: Animesh Kumar Dubey

package clitest

import (
	"flag"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

func TestRunSetsTheCommandLineAndCapturesStdout(t *testing.T) {
	main := func() {
		name := flag.String("name", "world", "who to greet")
		flag.Parse()
		fmt.Printf("hello %s, args %v\n", *name, flag.Args())
	}
	if got := Run(t, main, "-name", "gopher", "x"); got != "hello gopher, args [x]\n" {
		t.Fatalf("Run = %q", got)
	}
	// A second run gets a fresh flag set, so -name can be defined again.
	if got := Run(t, main); got != "hello world, args []\n" {
		t.Fatalf("second Run = %q", got)
	}
}

// The port must be one that nobody else is given by chance: a server test once
// failed because a listener on port 0 got the port before the server did.
func TestFreeAddrStaysOutOfTheRangeOfPortZero(t *testing.T) {
	seen := map[string]bool{}
	for i := 0; i < 20; i++ {
		addr := FreeAddr(t)
		_, p, err := net.SplitHostPort(addr)
		if err != nil {
			t.Fatal(err)
		}
		if port, _ := strconv.Atoi(p); port < 20000 || port > 31999 || seen[addr] {
			t.Fatalf("FreeAddr = %q after %v", addr, seen)
		}
		seen[addr] = true
	}
}

func TestFreeAddrAndWaitHTTPAndGet(t *testing.T) {
	addr := FreeAddr(t)
	if !strings.HasPrefix(addr, "127.0.0.1:") {
		t.Fatalf("FreeAddr = %q", addr)
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "pong")
	}))
	defer srv.Close()
	WaitHTTP(t, srv.URL, time.Second)
	if r := (&recorder{TB: t}); !r.do(func() { WaitHTTP(r, "http://"+addr, 50*time.Millisecond) }).failed {
		t.Fatal("WaitHTTP is content with a server that does not answer")
	}
	code, body := Get(t, srv.URL)
	if code != 200 || body != "pong" {
		t.Fatalf("Get = %d %q", code, body)
	}
}

func TestBackgroundStopsMainWithSIGINT(t *testing.T) {
	main := func() {
		sig := make(chan os.Signal, 1)
		signal.Notify(sig, syscall.SIGINT)
		defer signal.Stop(sig)
		fmt.Println("waiting")
		<-sig
		fmt.Println("stopped")
	}
	stop := Background(t, main)
	if out := stop(); out != "waiting\nstopped\n" {
		t.Fatalf("output %q", out)
	}
}

func TestInterruptDeliversSIGINT(t *testing.T) {
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT)
	defer signal.Stop(ch)
	Interrupt(t)
	select {
	case s := <-ch:
		if s != syscall.SIGINT {
			t.Fatalf("got %v", s)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no SIGINT")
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

func (r *recorder) do(fn func()) (same *recorder) {
	same = r
	defer func() {
		if v := recover(); v != nil && v != r {
			panic(v)
		}
	}()
	fn()
	return same
}

func TestGoldenWritesThenCompares(t *testing.T) {
	path := filepath.Join(t.TempDir(), "testdata", "out.golden")
	if r := (&recorder{TB: t}).do(func() {}); r.failed {
		t.Fatal("recorder failed on its own")
	}
	r := &recorder{TB: t}
	if r.do(func() { Golden(r, "one\n", path) }); !r.failed {
		t.Fatal("Golden passed without a golden file")
	}
	t.Setenv("UPDATE_GOLDEN", "1")
	r = &recorder{TB: t}
	if r.do(func() { Golden(r, "one\n", path) }); r.failed {
		t.Fatalf("update failed: %s", r.msg)
	}
	t.Setenv("UPDATE_GOLDEN", "")
	r = &recorder{TB: t}
	if r.do(func() { Golden(r, "one\n", path) }); r.failed {
		t.Fatalf("Golden failed against its own file: %s", r.msg)
	}
	r = &recorder{TB: t}
	if r.do(func() { Golden(r, "two\n", path) }); !r.failed || !strings.Contains(r.msg, "want: one") {
		t.Fatalf("Golden missed a change: %q", r.msg)
	}
}

func TestSameFilesFindsMissingAndChangedFiles(t *testing.T) {
	want, got := t.TempDir(), t.TempDir()
	write := func(dir, name, body string) {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(want, "a.json", "1")
	write(want, "b.json", "2")
	if err := os.Mkdir(filepath.Join(want, "sub"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(filepath.Join(got, "sub"), 0o755); err != nil {
		t.Fatal(err)
	}
	write(got, "a.json", "1")
	write(got, "b.json", "2")
	if r := (&recorder{TB: t}); r.do(func() { SameFiles(r, want, got) }).failed {
		t.Fatalf("identical folders reported different: %s", r.msg)
	}
	write(got, "b.json", "3")
	if r := (&recorder{TB: t}); !r.do(func() { SameFiles(r, want, got) }).failed {
		t.Fatal("a changed file went unnoticed")
	}
	os.Remove(filepath.Join(got, "b.json"))
	if r := (&recorder{TB: t}); !r.do(func() { SameFiles(r, want, got) }).failed {
		t.Fatal("a missing file went unnoticed")
	}
	if r := (&recorder{TB: t}); !r.do(func() { SameFiles(r, filepath.Join(want, "none"), got) }).failed {
		t.Fatal("a missing folder went unnoticed")
	}
}

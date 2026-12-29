// Package clitest runs a command's main inside a test: it sets the command
// line, captures what main prints, and stops a long-running server the same
// way Ctrl-C does. Only tests import it.
//
// Author: Animesh Kumar Dubey
package clitest

import (
	"flag"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

// Client is the HTTP client the helpers use. It keeps no idle connections,
// so a server under test can shut down at once (http.Server.Shutdown waits
// for open connections).
var Client = &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{DisableKeepAlives: true}}

// stdoutMu serialises the swap of os.Stdout, so two captures never mix.
var stdoutMu sync.Mutex

// Run calls main with args as its command-line arguments (after a fresh
// flag set, as a new process would have) and returns what it printed to
// os.Stdout. main must return: a call to os.Exit would end the test binary.
func Run(t testing.TB, main func(), args ...string) string {
	t.Helper()
	stdoutMu.Lock()
	defer stdoutMu.Unlock()
	savedArgs, savedFlags, savedStdout := os.Args, flag.CommandLine, os.Stdout
	defer func() { os.Args, flag.CommandLine, os.Stdout = savedArgs, savedFlags, savedStdout }()
	os.Args = append([]string{"cmd"}, args...)
	flag.CommandLine = flag.NewFlagSet("cmd", flag.ContinueOnError)

	r, w, err := os.Pipe()
	if err != nil {
		t.Fatalf("pipe: %v", err)
	}
	os.Stdout = w
	done := make(chan string)
	go func() {
		b, _ := io.ReadAll(r)
		done <- string(b)
	}()
	main()
	w.Close()
	out := <-done
	r.Close()
	return out
}

// freeAddrCalls counts the FreeAddr calls of this process.
var freeAddrCalls atomic.Int64

// FreeAddr returns a loopback address for a server under test to listen on.
// The port is free when FreeAddr looks, and nobody gets it by chance before
// the server takes it: it lies below the range that Linux (32768 up) and macOS
// (49152 up) use for port 0 and for outgoing connections. Each process starts
// at its own block of 12 ports, so test binaries that go test runs side by
// side do not pick the same one.
func FreeAddr(t testing.TB) string {
	t.Helper()
	const first, blocks, size = 20000, 1000, 12
	for i := 0; i < blocks*size; i++ {
		offset := (os.Getpid()%blocks*size + int(freeAddrCalls.Add(1)-1)) % (blocks * size)
		addr := net.JoinHostPort("127.0.0.1", strconv.Itoa(first+offset))
		if ln, err := net.Listen("tcp", addr); err == nil {
			ln.Close()
			return addr
		}
	}
	t.Fatal("no free port between 20000 and 31999")
	return ""
}

// WaitHTTP polls url until it answers (any status) or the timeout passes.
func WaitHTTP(t testing.TB, url string, timeout time.Duration) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for {
		resp, err := Client.Get(url)
		if err == nil {
			resp.Body.Close()
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("no answer from %s within %v: %v", url, timeout, err)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

// Interrupt sends SIGINT to this process, as Ctrl-C would. Call it only once
// the server under test has registered for the signal (signal.Notify or
// signal.NotifyContext), or the test binary itself stops.
func Interrupt(t testing.TB) {
	t.Helper()
	if err := syscall.Kill(os.Getpid(), syscall.SIGINT); err != nil {
		t.Fatalf("kill: %v", err)
	}
}

// Background runs main with args in the background, like Run, and returns
// a stop function that sends SIGINT (as Ctrl-C would) until main returns,
// then returns what main printed. While main runs, the test binary itself
// listens for SIGINT, so a signal sent before main has registered its own
// handler is not fatal: stop simply sends another one.
func Background(t testing.TB, main func(), args ...string) (stop func() string) {
	t.Helper()
	guard := make(chan os.Signal, 16)
	signal.Notify(guard, syscall.SIGINT)
	done := make(chan string, 1)
	go func() { done <- Run(t, main, args...) }()
	return func() string {
		t.Helper()
		defer signal.Stop(guard)
		tick := time.NewTicker(100 * time.Millisecond)
		defer tick.Stop()
		deadline := time.After(30 * time.Second)
		for {
			Interrupt(t)
			select {
			case out := <-done:
				return out
			case <-tick.C:
			case <-deadline:
				t.Fatal("main did not return after SIGINT")
				return ""
			}
		}
	}
}

// Get fetches url and returns the status code and body.
func Get(t testing.TB, url string) (int, string) {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	resp, body := Do(t, req)
	return resp.StatusCode, body
}

// Do sends req with Client and returns the response and its body.
func Do(t testing.TB, req *http.Request) (*http.Response, string) {
	t.Helper()
	resp, err := Client.Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", req.Method, req.URL, err)
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read %s: %v", req.URL, err)
	}
	return resp, string(b)
}

// Golden compares got with the file at path. With UPDATE_GOLDEN=1 in the
// environment it writes got to path instead (review the diff afterwards).
func Golden(t testing.TB, got, path string) {
	t.Helper()
	if os.Getenv("UPDATE_GOLDEN") != "" {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(got), 0o644); err != nil {
			t.Fatal(err)
		}
		return
	}
	want, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read %s: %v (create it with UPDATE_GOLDEN=1 go test)", path, err)
	}
	if got != string(want) {
		t.Errorf("output differs from %s (refresh it with UPDATE_GOLDEN=1 go test if the change is intended)\n%s", path, Diff(string(want), got))
	}
}

// SameFiles checks that every file in wantDir has an identical copy in gotDir
// and that gotDir has no other files.
func SameFiles(t testing.TB, wantDir, gotDir string) {
	t.Helper()
	want, err := os.ReadDir(wantDir)
	if err != nil {
		t.Fatal(err)
	}
	got, err := os.ReadDir(gotDir)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != len(want) {
		t.Errorf("%s has %d files, %s has %d", gotDir, len(got), wantDir, len(want))
	}
	for _, e := range want {
		if e.IsDir() {
			continue
		}
		w, err := os.ReadFile(filepath.Join(wantDir, e.Name()))
		if err != nil {
			t.Fatal(err)
		}
		g, err := os.ReadFile(filepath.Join(gotDir, e.Name()))
		if err != nil {
			t.Errorf("missing %s: %v", e.Name(), err)
			continue
		}
		if string(g) != string(w) {
			t.Errorf("%s differs from the committed copy\n%s", e.Name(), Diff(string(w), string(g)))
		}
	}
}

// Diff returns the first line where want and got differ, with its number.
func Diff(want, got string) string {
	w, g := strings.Split(want, "\n"), strings.Split(got, "\n")
	for i := 0; i < len(w) || i < len(g); i++ {
		var wl, gl string
		if i < len(w) {
			wl = w[i]
		}
		if i < len(g) {
			gl = g[i]
		}
		if wl != gl {
			return "line " + strconv.Itoa(i+1) + ":\n  want: " + wl + "\n  got:  " + gl
		}
	}
	return "(no difference)"
}

// Package clitest runs a command's main inside a test: with its own command
// line, with what it prints captured, and, for a server, stopped by the same
// signal as Ctrl-C. Only tests import it.
//
// Author: Animesh Kumar Dubey
package clitest

import (
	"flag"
	"io"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"testing"
	"time"
)

// one keeps two captures of os.Stdout apart.
var one sync.Mutex

// Run calls main with args and returns what it printed. main must return:
// os.Exit would end the test.
func Run(t testing.TB, main func(), args ...string) string {
	t.Helper()
	one.Lock()
	defer one.Unlock()
	oldArgs, oldFlags, oldOut := os.Args, flag.CommandLine, os.Stdout
	defer func() { os.Args, flag.CommandLine, os.Stdout = oldArgs, oldFlags, oldOut }()
	os.Args = append([]string{"command"}, args...)
	flag.CommandLine = flag.NewFlagSet("command", flag.ContinueOnError)
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	os.Stdout = w
	printed := make(chan string)
	go func() {
		b, _ := io.ReadAll(r)
		printed <- string(b)
	}()
	main()
	w.Close()
	return <-printed
}

// Background runs main until the returned function is called, which sends
// SIGINT and returns what main printed. A signal that arrives before main
// listens for it is caught here, and sent again.
func Background(t testing.TB, main func(), args ...string) (stop func() string) {
	t.Helper()
	guard := make(chan os.Signal, 1)
	signal.Notify(guard, syscall.SIGINT)
	out := make(chan string, 1)
	go func() { out <- Run(t, main, args...) }()
	return func() string {
		defer signal.Stop(guard)
		for {
			if err := syscall.Kill(os.Getpid(), syscall.SIGINT); err != nil {
				t.Error(err)
			}
			select {
			case s := <-out:
				return s
			case <-time.After(100 * time.Millisecond):
			}
		}
	}
}

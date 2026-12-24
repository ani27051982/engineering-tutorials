// Tests for the command helpers.
//
// Author: Animesh Kumar Dubey

package clitest

import (
	"flag"
	"fmt"
	"os"
	"os/signal"
	"syscall"
	"testing"
)

func TestRunCapturesOutputAndRestoresTheCommandLine(t *testing.T) {
	args := os.Args[0]
	got := Run(t, func() {
		n := flag.Int("n", 1, "")
		flag.Parse()
		fmt.Println("n is", *n)
	}, "-n", "7")
	if got != "n is 7\n" || os.Args[0] != args {
		t.Errorf("%q, %v", got, os.Args[0])
	}
}

func TestBackgroundStopsWithAnInterrupt(t *testing.T) {
	stop := Background(t, func() {
		c := make(chan os.Signal, 1)
		signal.Notify(c, syscall.SIGINT)
		<-c
		fmt.Print("bye")
	})
	if got := stop(); got != "bye" {
		t.Errorf("%q", got)
	}
}

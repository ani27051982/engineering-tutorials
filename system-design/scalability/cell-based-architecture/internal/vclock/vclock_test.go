// Tests of the virtual clock.
//
// Author: Animesh Kumar Dubey

package vclock

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"
)

var ctx = context.Background()

func TestTasksTakeTurnsInTheOrderOfTheirTimes(t *testing.T) {
	for run := 0; run < 20; run++ { // the same every time
		c := New()
		var got []string
		for i, d := range []time.Duration{3, 1, 2} {
			c.Go(func() {
				for k := 0; k < 2; k++ {
					if err := c.Sleep(ctx, d*time.Second); err != nil {
						t.Error(err)
					}
					got = append(got, fmt.Sprintf("%d@%v", i, c.Since()))
				}
			})
		}
		c.Run()
		// Task 0 wakes at 3 and 6, task 1 at 1 and 2, task 2 at 2 and 4. At 2 s
		// the one that fell asleep first goes first.
		if s := strings.Join(got, " "); s != "1@1s 2@2s 1@2s 0@3s 2@4s 0@6s" {
			t.Fatal(s)
		}
	}
}

func TestRunForLeavesTheOthersAsleep(t *testing.T) {
	c := New()
	n := 0
	c.Go(func() {
		for i := 0; i < 5; i++ {
			_ = c.Sleep(ctx, time.Second)
			n++
		}
	})
	c.RunFor(2500 * time.Millisecond)
	if n != 2 || c.Since() != 2500*time.Millisecond {
		t.Errorf("%d rounds at %v", n, c.Since())
	}
	c.Run()
	if n != 5 || c.Since() != 5*time.Second {
		t.Errorf("%d rounds at %v", n, c.Since())
	}
}

func TestDeadlines(t *testing.T) {
	c := New()
	outer, cancel := c.WithTimeout(ctx, time.Second)
	defer cancel()
	inner, cancel2 := c.WithTimeout(outer, time.Hour) // the earlier one stays in force
	defer cancel2()
	if err := c.Sleep(inner, 400*time.Millisecond); err != nil {
		t.Error(err)
	}
	if err := c.Sleep(inner, time.Minute); !errors.Is(err, context.DeadlineExceeded) || c.Since() != time.Second {
		t.Errorf("%v at %v", err, c.Since())
	}
	if err := c.Sleep(inner, time.Minute); err == nil || c.Since() != time.Second {
		t.Errorf("after the deadline: %v at %v", err, c.Since())
	}
}

func TestCancelledSleep(t *testing.T) {
	c := New()
	gone, cancel := context.WithCancel(ctx)
	var err error
	c.Go(func() { err = c.Sleep(gone, time.Second) })
	c.Go(cancel)
	c.Run()
	if !errors.Is(err, context.Canceled) {
		t.Errorf("%v", err)
	}
	if err := c.Sleep(gone, time.Second); err == nil || c.Since() != time.Second {
		t.Errorf("%v at %v", err, c.Since())
	}
}

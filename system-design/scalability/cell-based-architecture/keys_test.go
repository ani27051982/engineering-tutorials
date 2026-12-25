// Tests of the signed strings, the errors and the real clock.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"encoding/hex"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

const secretA, secretB = "00112233445566778899aabbccddeeff", "ffeeddccbbaa99887766554433221100"

func TestRotateAKey(t *testing.T) {
	r, err := ParseKeys("login", "a:"+secretA)
	if err != nil {
		t.Fatal(err)
	}
	old := r.Sign("hello world")
	if err := r.Add("b", []byte(strings.Repeat("b", 16))); err != nil {
		t.Fatal(err)
	}
	if r.Remove("a") == nil || r.Use("nobody") == nil {
		t.Error("the signing key was removed, or an unknown key signs")
	}
	if err := r.Use("b"); err != nil {
		t.Fatal(err)
	}
	fresh := r.Sign("hello world")
	for _, s := range []string{old, fresh} {
		if got, err := r.Open(s); err != nil || got != "hello world" {
			t.Errorf("%q %v", got, err)
		}
	}
	if err := r.Remove("a"); err != nil {
		t.Fatal(err)
	}
	if _, err := r.Open(old); err == nil {
		t.Error("signed with a key that was removed")
	}
}

func TestOpenRefusesWhatWasNotSigned(t *testing.T) {
	r, _ := ParseKeys("login", "a:"+secretA)
	other, _ := ParseKeys("hop", "a:"+secretA) // the same secret for another purpose
	good := r.Sign("x")
	for _, bad := range []string{"", ".", "a", "a..", good + "x", good[1:], "b" + good[1:], strings.Replace(good, ".", "", 1), other.Sign("x"), good + ".AAAA"} {
		if got, err := r.Open(bad); err == nil {
			t.Errorf("%q opened as %q", bad, got)
		}
	}
}

func TestParseKeys(t *testing.T) {
	r, err := ParseKeys("hop", "new:"+secretB+",old:"+secretA)
	if err != nil || !strings.HasPrefix(r.Sign("x"), "new.") {
		t.Errorf("the first key signs: %v", err)
	}
	for _, bad := range []string{"a", "a:zz", "a:" + secretA[:8], "A B:" + secretA, "a:" + secretA + ",b:1", ":" + secretA} {
		_, err := ParseKeys("hop", bad)
		if err == nil {
			t.Errorf("%q was accepted", bad)
		} else if strings.Contains(err.Error(), secretA[:8]) {
			t.Errorf("the message holds a secret: %v", err)
		}
	}
	if x, y := randomKeys("hop").Sign("x"), randomKeys("hop").Sign("x"); x == y {
		t.Error("two random rings have the same key")
	}
}

func TestLogins(t *testing.T) {
	clock := vclock.New()
	ring, _ := ParseKeys("login", "a:"+secretA)
	l := NewLogins(ring, clock)
	token := l.Issue("acme", time.Minute)
	if c, err := l.Open(token); c != "acme" || err != nil {
		t.Errorf("%q %v", c, err)
	}
	for _, bad := range []string{"", "x", ring.Sign("acme"), ring.Sign("acme soon"), ring.Sign("ac me 99999999999"), ring.Sign(" 99999999999")} {
		if _, err := l.Open(bad); !errors.Is(err, ErrLogin) {
			t.Errorf("%q: %v", bad, err)
		}
	}
	_ = clock.Sleep(ctx, time.Minute)
	if _, err := l.Open(token); !errors.Is(err, ErrLogin) || !strings.Contains(err.Error(), "expired") {
		t.Errorf("expired: %v", err)
	}
}

func TestReasonOf(t *testing.T) {
	for _, x := range []struct {
		err  error
		want *Error
	}{{fmt.Errorf("%w: more", ErrFull), ErrFull}, {context.DeadlineExceeded, ErrDeadline}, {context.Canceled, ErrDeadline}, {errors.New("?"), ErrInternal},
		{&movedError{"c", 2}, ErrMoved}} {
		if got := ReasonOf(x.err); got != x.want {
			t.Errorf("%v: %v", x.err, got)
		}
	}
}

func TestRealClock(t *testing.T) {
	c := RealClock()
	start := c.Now()
	if err := c.Sleep(ctx, 5*time.Millisecond); err != nil || c.Now().Sub(start) < 5*time.Millisecond {
		t.Errorf("slept %v, %v", c.Now().Sub(start), err)
	}
	short, cancel := c.WithTimeout(ctx, time.Millisecond)
	defer cancel()
	if err := c.Sleep(short, time.Hour); !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("%v", err)
	}
	done := make(chan bool)
	c.Go(func() { close(done) })
	<-done
	stopped, stop := context.WithCancel(ctx)
	n := 0
	every(stopped, c, time.Microsecond, func() {
		if n++; n == 3 {
			stop()
		}
	})
	if n != 3 {
		t.Errorf("%d rounds", n)
	}
	if len(hex.EncodeToString(randomBytes(4))) != 8 {
		t.Error("randomBytes")
	}
}

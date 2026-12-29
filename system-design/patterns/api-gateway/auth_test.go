// Unit tests for auth.go: signing, verification failures, clock skew and
// the three-step key rotation.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"strconv"
	"strings"
	"testing"
	"time"
)

func ring(t *testing.T, c *ManualClock) *KeyRing {
	t.Helper()
	k := NewKeyRing(c.Now)
	if err := k.Rotate("k1", []byte("secret-number-one-16"), 0); err != nil {
		t.Fatal(err)
	}
	return k
}

func TestSignAndVerify(t *testing.T) {
	c := NewManualClock(t0)
	k := ring(t, c)
	tok, err := k.Sign(Claims{Subject: "alice", Tier: "gold", Expiry: t0.Add(time.Minute).Unix()})
	if err != nil || !strings.HasPrefix(tok, "k1.") || strings.Count(tok, ".") != 2 {
		t.Fatalf("token %q %v", tok, err)
	}
	got, err := k.Verify(tok)
	if err != nil || got.Subject != "alice" || got.Tier != "gold" {
		t.Fatalf("%+v %v", got, err)
	}
}

func TestVerifyFailures(t *testing.T) {
	c := NewManualClock(t0)
	k := ring(t, c)
	tok, _ := k.Sign(Claims{Subject: "alice", Expiry: t0.Add(time.Minute).Unix()})
	parts := strings.Split(tok, ".")
	other := NewKeyRing(c.Now)
	_ = other.Rotate("k1", []byte("a-different-secret!!"), 0)
	forged, _ := other.Sign(Claims{Subject: "mallory", Expiry: t0.Add(time.Hour).Unix()})
	cases := map[string]struct {
		token string
		want  error
	}{
		"two parts":       {parts[0] + "." + parts[1], ErrMalformed},
		"payload swapped": {parts[0] + "." + strings.Split(forged, ".")[1] + "." + parts[2], ErrBadSignature},
		"wrong secret":    {forged, ErrBadSignature},
		"unknown kid":     {"zz." + parts[1] + "." + parts[2], ErrUnknownKey},
		"bad base64 sig":  {parts[0] + "." + parts[1] + ".!!", ErrMalformed},
	}
	for name, cs := range cases {
		if _, err := k.Verify(cs.token); !errors.Is(err, cs.want) {
			t.Errorf("%s: got %v want %v", name, err, cs.want)
		}
	}
}

func TestExpiryWithSkew(t *testing.T) {
	c := NewManualClock(t0)
	k := ring(t, c)
	tok, _ := k.Sign(Claims{Subject: "a", Expiry: t0.Add(time.Minute).Unix()})
	c.Advance(time.Minute + 20*time.Second) // inside the 30 s skew allowance
	if _, err := k.Verify(tok); err != nil {
		t.Fatalf("within skew: %v", err)
	}
	c.Advance(11 * time.Second)
	if _, err := k.Verify(tok); !errors.Is(err, ErrExpired) {
		t.Fatalf("got %v", err)
	}
}

func TestRotationThreeSteps(t *testing.T) {
	c := NewManualClock(t0)
	issuer := ring(t, c)
	gateway := ring(t, c) // same k1 secret
	oldTok, _ := issuer.Sign(Claims{Subject: "a", Expiry: t0.Add(time.Hour).Unix()})

	// Step 1: every verifier learns k2 first.
	if err := gateway.AddKey("k2", []byte("secret-number-two-16")); err != nil {
		t.Fatal(err)
	}
	// Step 2: the issuer starts signing with k2.
	_ = issuer.AddKey("k2", []byte("secret-number-two-16"))
	_ = issuer.Activate("k2")
	newTok, _ := issuer.Sign(Claims{Subject: "a", Expiry: t0.Add(time.Hour).Unix()})
	for _, tok := range []string{oldTok, newTok} {
		if _, err := gateway.Verify(tok); err != nil {
			t.Fatalf("both tokens must verify during rotation: %v", err)
		}
	}
	// Step 3: retire k1 after the longest token lifetime.
	_ = gateway.Activate("k2")
	if err := gateway.Retire("k1", time.Hour); err != nil {
		t.Fatal(err)
	}
	c.Advance(59 * time.Minute)
	if _, err := gateway.Verify(oldTok); err != nil {
		t.Fatalf("still in grace: %v", err)
	}
	c.Advance(time.Minute)
	if _, err := gateway.Verify(oldTok); !errors.Is(err, ErrRetiredKey) {
		t.Fatalf("got %v", err)
	}
	if got := gateway.States(); strings.Join(got, ",") != "k1=retired,k2=active" {
		t.Fatalf("states %v", got)
	}
	if err := gateway.Retire("k2", 0); err == nil {
		t.Fatal("the active key must not be retirable")
	}
}

func TestAddKeyValidation(t *testing.T) {
	k := NewKeyRing(nil)
	if k.AddKey("a.b", []byte("0123456789abcdef")) == nil || k.AddKey("a", []byte("short")) == nil {
		t.Fatal("bad keys accepted")
	}
	if _, err := k.Sign(Claims{Subject: "x"}); err == nil {
		t.Fatal("signing without an active key")
	}
}

func TestActivatingTheOldKeyAgainKeepsIt(t *testing.T) {
	c := NewManualClock(t0)
	k := ring(t, c)
	if err := k.Rotate("k2", []byte("secret-number-two-16"), 10*time.Minute); err != nil {
		t.Fatal(err)
	}
	if err := k.Activate("k1"); err != nil { // k2 turned out to be bad: go back
		t.Fatal(err)
	}
	c.Advance(11 * time.Minute) // past the end of k1's old grace period
	tok, _ := k.Sign(Claims{Subject: "a", Expiry: c.Now().Add(time.Hour).Unix()})
	if _, err := k.Verify(tok); err != nil {
		t.Fatalf("fresh token of the active key: %v (states %v)", err, k.States())
	}
	// Once the grace period is over there is no way back.
	if err := k.Rotate("k3", []byte("secret-number-3-16bt"), time.Minute); err != nil {
		t.Fatal(err)
	}
	c.Advance(2 * time.Minute)
	if err := k.Activate("k1"); err == nil {
		t.Fatal("a retired key was made active")
	}
}

// Verify runs in every request while the admin API rotates keys. The race
// detector (go test -race) is what makes this test strict.
func TestVerifyWhileKeysRotate(t *testing.T) {
	k := NewKeyRing(nil)
	_ = k.Rotate("k0", []byte("0123456789abcdef"), 0)
	tok, _ := k.Sign(Claims{Subject: "a", Expiry: time.Now().Add(time.Hour).Unix()})
	done := make(chan struct{})
	go func() {
		defer close(done)
		for i := 1; i <= 200; i++ {
			_ = k.Rotate("k"+strconv.Itoa(i), []byte("0123456789abcdef"), time.Hour)
		}
	}()
	for running := true; running; {
		select {
		case <-done:
			running = false
		default:
		}
		if _, err := k.Verify(tok); err != nil {
			t.Fatalf("token of a key in its grace period: %v", err)
		}
	}
}

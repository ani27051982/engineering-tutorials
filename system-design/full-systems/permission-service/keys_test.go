// Tests for key rings, both tokens, signed calls and request bodies.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

var testSecret = bytes.Repeat([]byte("not a secret "), 3) // obviously fake

func ring(t *testing.T, purpose string) *KeyRing {
	t.Helper()
	r, err := NewKeyRing(purpose, "k1", testSecret)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func TestSignedStrings(t *testing.T) {
	r := ring(t, "login")
	s := r.Sign("hello")
	if got, err := r.Open(s); err != nil || got != "hello" {
		t.Fatalf("%q %v", got, err)
	}
	flipped := []byte(s)
	flipped[len("k1.")+1] ^= 1
	for name, bad := range map[string]string{"empty": "", "one part": "abc", "two parts": "k1.abc", "other payload": string(flipped), "cut": s[:len(s)-2],
		"no base64": s[:strings.LastIndex(s, ".")+1] + "!!", "unknown key": "k9" + s[2:]} {
		if _, err := r.Open(bad); !errors.Is(err, ErrSignature) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if _, err := ring(t, "freshness").Open(s); err == nil {
		t.Error("a login token was accepted as a freshness token")
	}
	// Signed correctly, but with a payload that is no base64.
	odd := "k1.%%%"
	if _, err := r.Open(odd + "." + b64.EncodeToString(r.mac(testSecret, odd))); !errors.Is(err, ErrSignature) {
		t.Errorf("odd payload: %v", err)
	}
}

func TestKeyRotation(t *testing.T) {
	r := ring(t, "login")
	old := r.Sign("x")
	if err := r.Add("k2", RandomSecret()); err != nil {
		t.Fatal(err)
	}
	if r.Remove("k1") == nil {
		t.Error("the signing key was removed")
	}
	if r.Use("k3") == nil || r.Use("k2") != nil {
		t.Error("only a known key can sign")
	}
	if s := r.Sign("x"); !strings.HasPrefix(s, "k2.") {
		t.Errorf("signed with %s", s)
	}
	if _, err := r.Open(old); err != nil {
		t.Errorf("the old key must verify until it is removed: %v", err)
	}
	if err := r.Remove("k1"); err != nil {
		t.Error(err)
	}
	if _, err := r.Open(old); err == nil {
		t.Error("a removed key still verifies")
	}
	if r.Add("k4", []byte("short")) == nil || r.Add("a.b", testSecret) == nil {
		t.Error("a bad key was accepted")
	}
}

func TestParseKeys(t *testing.T) {
	a, b := strings.Repeat("ab", 16), strings.Repeat("cd", 16)
	r, err := ParseKeys("login", "new:"+a+",old:"+b)
	if err != nil || !strings.HasPrefix(r.Sign("x"), "new.") || len(r.keys) != 2 {
		t.Fatalf("%v", err)
	}
	for _, bad := range []string{"new", "new:xyz", "new:abcd", "new:" + a + ",old:abcd", "new:" + a + ",new:" + b} {
		_, err := ParseKeys("login", bad)
		if err == nil || strings.Contains(err.Error(), "abcd") || strings.Contains(err.Error(), a) {
			t.Errorf("%q: %v", bad, err)
		}
	}
	if r, err := ParseKeys("login", ""); err != nil || r.Sign("x") == "" {
		t.Errorf("a random key: %v", err)
	}
}

func TestFreshnessTokens(t *testing.T) {
	f := NewFreshnessTokens(ring(t, "freshness"), "store-1")
	snap := Snapshot{42, Epoch.Add(time.Second)}
	token := f.Issue(snap)
	if got, err := f.Open(token); err != nil || got.Version != 42 || !got.AsOf.Equal(snap.AsOf) {
		t.Errorf("%+v %v", got, err)
	}
	if got, err := f.Open(""); err != nil || got.Version != 0 {
		t.Errorf("no token: %+v %v", got, err)
	}
	for name, bad := range map[string]string{"made up": "42", "another store": NewFreshnessTokens(ring(t, "freshness"), "store-2").Issue(snap),
		"odd payload": f.ring.Sign("store-1 many")} {
		if _, err := f.Open(bad); !errors.Is(err, ErrBadToken) {
			t.Errorf("%s: %v", name, err)
		}
	}
}

func TestLogins(t *testing.T) {
	clock := NewManualClock(Epoch)
	l := NewLogins(ring(t, "login"), clock)
	token := l.Issue("docs", time.Minute)
	if app, err := l.Open(token); err != nil || app != "docs" {
		t.Errorf("%q %v", app, err)
	}
	clock.Advance(time.Minute)
	for _, bad := range []string{token, "forged", l.ring.Sign("docs"), ""} {
		_, err := l.Open(bad)
		wantErr(t, err, ErrLogin)
	}
}

func signedCall(h *Hop, body string) *http.Request {
	r := httptest.NewRequest("POST", "/v1/write", strings.NewReader(body))
	r.Header.Set(HeaderRequestID, "r1")
	h.Sign(r, []byte(body), "docs", 1500*time.Millisecond)
	return r
}

func TestOnlySignedCallsGetIn(t *testing.T) {
	clock := NewManualClock(Epoch)
	keys := ring(t, "hop")
	h := NewHop(keys, clock)
	r := signedCall(h, "{}")
	app, budget, err := h.Verify(r, []byte("{}"))
	if err != nil || app != "docs" || budget != 1500*time.Millisecond {
		t.Errorf("%q %v %v", app, budget, err)
	}
	_, _, err = h.Verify(r, []byte("{}"))
	wantErr(t, err, ErrUnsigned) // the same call again
	for name, change := range map[string]func(*http.Request){
		"other app":    func(r *http.Request) { r.Header.Set(headerApp, "directory") },
		"more time":    func(r *http.Request) { r.Header.Set(headerBudget, "99999") },
		"other path":   func(r *http.Request) { r.URL.Path = "/v1/check" },
		"no signature": func(r *http.Request) { r.Header.Del(headerSignature) },
		"other server": func(r *http.Request) { r.Header.Set(headerTarget, "us-east-1") },
	} {
		r := signedCall(h, "{}")
		change(r)
		if _, _, err := h.Verify(r, []byte("{}")); !errors.Is(err, ErrUnsigned) {
			t.Errorf("%s: %v", name, err)
		}
	}
	_, _, err = h.Verify(signedCall(h, "{}"), []byte("{ }"))
	wantErr(t, err, ErrUnsigned)
	late := signedCall(h, "{}")
	clock.Advance(hopWindow + time.Second)
	_, _, err = h.Verify(late, []byte("{}"))
	wantErr(t, err, ErrUnsigned)
	clock.Advance(3 * hopWindow)
	if _, _, err := h.Verify(signedCall(h, "{}"), []byte("{}")); err != nil || len(h.seen) != 1 {
		t.Errorf("%v, %d numbers remembered", err, len(h.seen))
	}
}

type brokenBody struct{}

func (brokenBody) Read([]byte) (int, error) { return 0, io.ErrUnexpectedEOF }

func TestBodies(t *testing.T) {
	for want, body := range map[error]io.Reader{ErrTooLarge: strings.NewReader(strings.Repeat("x", maxBody+1)), ErrBadRequest: brokenBody{}} {
		_, err := readBody(httptest.NewRecorder(), httptest.NewRequest("POST", "/", body))
		wantErr(t, err, want)
	}
	var q CheckRequest
	for _, bad := range []string{"", "[]", `{"object":"nonsense"}`, `{"tokn":"x"}`, `{} {}`, `{}}`, `{}]`, `{} x`} {
		wantErr(t, decode([]byte(bad), &q), ErrBadRequest)
	}
}

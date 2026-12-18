// Unit tests for the HMAC cookie: signing, tampering, expiry and key
// rotation.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"strings"
	"testing"
	"time"
)

func TestCookieRoundTrip(t *testing.T) {
	c := NewCookieCodec("k1", []byte("secret"))
	v := c.Encode(Pin{Primary: "b2", Secondary: "b4"}, Epoch)
	if !strings.HasPrefix(v, "v1.k1.b2.b4.") || len(strings.Split(v, ".")) != 6 {
		t.Fatalf("format: %s", v)
	}
	p, err := c.Decode(v, Epoch.Add(time.Hour))
	if err != nil || p.Primary != "b2" || p.Secondary != "b4" || p.KeyID != "k1" || !p.Expires.Equal(Epoch.Add(8*time.Hour)) {
		t.Fatalf("decode: %+v %v", p, err)
	}
}

func TestCookieRejectsEveryEdit(t *testing.T) {
	c := NewCookieCodec("k1", []byte("secret"))
	v := c.Encode(Pin{Primary: "b2", Secondary: "b4"}, Epoch)
	parts := strings.Split(v, ".")
	for i, edit := range []string{"", "", "b1", "b1", "4102444800", ""} {
		if edit == "" {
			continue
		}
		forged := append([]string(nil), parts...)
		forged[i] = edit
		if _, err := c.Decode(strings.Join(forged, "."), Epoch); err != ErrCookieTampered {
			t.Errorf("edited field %d to %s: got %v, want tampered", i, edit, err)
		}
	}
	mac := parts[5]
	flipped := append([]string(nil), parts...)
	last := "A"
	if mac[21] == 'A' {
		last = "B"
	}
	flipped[5] = mac[:21] + last
	if _, err := c.Decode(strings.Join(flipped, "."), Epoch); err != ErrCookieTampered {
		t.Errorf("flipped MAC: %v", err)
	}
	other := NewCookieCodec("k1", []byte("another secret"))
	if _, err := other.Decode(v, Epoch); err != ErrCookieTampered {
		t.Errorf("wrong secret: %v", err)
	}
}

func TestCookieMalformedAndExpired(t *testing.T) {
	c := NewCookieCodec("k1", []byte("secret"))
	for _, v := range []string{"", "b1", "v1.k1.b1.b2.123", "v2.k1.b1.b2.123.mac", "v1.k1..b2.123.mac", "v1.k1.b1.b2.notanumber.mac"} {
		if _, err := c.Decode(v, Epoch); err != ErrCookieMalformed {
			t.Errorf("%q: got %v, want malformed", v, err)
		}
	}
	v := c.Encode(Pin{Primary: "b1"}, Epoch)
	if _, err := c.Decode(v, Epoch.Add(8*time.Hour-time.Second)); err != nil {
		t.Errorf("one second before expiry: %v", err)
	}
	if _, err := c.Decode(v, Epoch.Add(8*time.Hour)); err != ErrCookieExpired {
		t.Errorf("at expiry: %v", err)
	}
}

func TestCookieKeyRotation(t *testing.T) {
	old := NewCookieCodec("k1", []byte("one"))
	v1 := old.Encode(Pin{Primary: "b3"}, Epoch)
	rotating := &CookieCodec{Keys: []CookieKey{{"k2", []byte("two")}, {"k1", []byte("one")}}, TTL: 8 * time.Hour}
	if p, err := rotating.Decode(v1, Epoch); err != nil || p.KeyID != "k1" {
		t.Fatalf("old key must still verify during rotation: %+v %v", p, err)
	}
	if v2 := rotating.Encode(Pin{Primary: "b3"}, Epoch); !strings.HasPrefix(v2, "v1.k2.") {
		t.Fatalf("new cookies must be signed with the first key: %s", v2)
	}
	retired := &CookieCodec{Keys: []CookieKey{{"k2", []byte("two")}}}
	if _, err := retired.Decode(v1, Epoch); err != ErrCookieUnknownKey {
		t.Fatalf("retired key: %v", err)
	}
}

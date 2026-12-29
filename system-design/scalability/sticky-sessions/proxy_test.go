// Unit tests for the proxy pieces that need no network.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"net/http/httptest"
	"testing"
)

func TestClientIPTrustsForwardedForOnlyFromLoopback(t *testing.T) {
	pool, _ := testPool(2)
	for _, c := range []struct {
		trust  bool
		remote string
		xff    string
		want   string
	}{
		{false, "127.0.0.1:5000", "203.0.113.9", "127.0.0.1"},                 // not trusted at all
		{true, "127.0.0.1:5000", "203.0.113.9", "203.0.113.9"},                // trusted hop on this host
		{true, "127.0.0.1:5000", "6.6.6.6, 203.0.113.9", "203.0.113.9"},       // the client's own entry is ignored
		{true, "192.0.2.50:5000", "203.0.113.9", "192.0.2.50"},                // a remote client cannot pick its IP
		{true, "[::1]:5000", "not-an-ip", "::1"},                              // garbage is ignored
		{true, "127.0.0.1:5000", "", "127.0.0.1"},                             // no header
		{true, "[::1]:5000", "2001:db8::7", "2001:db8::7"},                    // IPv6
		{false, "198.51.100.7:443", "", "198.51.100.7"},                       // the NAT address everyone shares
		{true, "127.0.0.1:5000", "198.51.100.7,198.51.100.8", "198.51.100.8"}, // last entry wins
	} {
		p, err := NewProxy(ProxyConfig{Method: SessionHash{}, Pool: pool, TrustForwardedFor: c.trust})
		if err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = c.remote
		if c.xff != "" {
			r.Header.Set("X-Forwarded-For", c.xff)
		}
		if got := p.clientIP(r); got != c.want {
			t.Errorf("trust=%v remote=%s xff=%q: got %s, want %s", c.trust, c.remote, c.xff, got, c.want)
		}
	}
}

// Bug: only the first X-Forwarded-For line was read. A hop that adds a line of
// its own leaves the client's line first, so the client chose its address.
func TestClientIPReadsEveryForwardedForLine(t *testing.T) {
	pool, _ := testPool(2)
	p, err := NewProxy(ProxyConfig{Method: SessionHash{}, Pool: pool, TrustForwardedFor: true})
	if err != nil {
		t.Fatal(err)
	}
	r := httptest.NewRequest("GET", "/", nil)
	r.RemoteAddr = "127.0.0.1:5000"
	r.Header.Add("X-Forwarded-For", "6.6.6.6")     // written by the client
	r.Header.Add("X-Forwarded-For", "203.0.113.9") // written by the hop
	if got := p.clientIP(r); got != "203.0.113.9" {
		t.Fatalf("client address %s, want the one of the last line", got)
	}
}

func TestNewProxyNeedsAStickTable(t *testing.T) {
	if _, err := NewProxy(ProxyConfig{Method: SessionHash{}, Pool: NewPool(nil, nil)}); err == nil {
		t.Fatal("a pool without a stick table was accepted")
	}
}

func TestShortHashHidesTheSessionID(t *testing.T) {
	h := ShortHash("load-000001")
	if h == "" || h == "load-000001" || h != ShortHash("load-000001") || h == ShortHash("load-000002") {
		t.Fatalf("ShortHash: %q", h)
	}
}

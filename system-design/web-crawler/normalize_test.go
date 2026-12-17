// Unit tests for normalize.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"errors"
	"net/url"
	"sync"
	"testing"
)

func TestNormalize(t *testing.T) {
	base, _ := url.Parse("http://Example.com/blog/post?id=1")
	cases := []struct{ in, want string }{
		{"HTTP://Example.COM", "http://example.com/"},
		{"http://example.com:80/a", "http://example.com/a"},
		{"https://example.com:443/a", "https://example.com/a"},
		{"http://example.com:8080/a", "http://example.com:8080/a"},
		{"http://example.com./a", "http://example.com/a"},
		{"http://example.com/a#section", "http://example.com/a"},
		{"http://user:pw@example.com/a", "http://example.com/a"},
		{"http://example.com/a/./b/../c", "http://example.com/a/c"},
		{"http://example.com/a/b/../", "http://example.com/a/"},
		{"http://example.com/%7euser/%2fx", "http://example.com/~user/%2Fx"},
		{"http://example.com/?b=2&a=1", "http://example.com/?a=1&b=2"},
		{"http://example.com/?", "http://example.com/"},
		{"http://example.com/?utm_source=x&id=7&UTM_medium=y", "http://example.com/?id=7"},
		{"http://example.com/About", "http://example.com/About"}, // paths are case-sensitive
		{"other", "http://example.com/blog/other"},
		{"../up", "http://example.com/up"},
		{"/root?x=1#f", "http://example.com/root?x=1"},
		{"//cdn.example.com/img", "http://cdn.example.com/img"},
		{"?page=2", "http://example.com/blog/post?page=2"},
		{"  /spaces  ", "http://example.com/spaces"},
		{"http://[::1]:8080/x", "http://[::1]:8080/x"},
	}
	for _, c := range cases {
		got, err := Normalize(c.in, base)
		if err != nil || got != c.want {
			t.Errorf("Normalize(%q) = %q, %v; want %q", c.in, got, err, c.want)
		}
	}
}

func TestNormalizeRejects(t *testing.T) {
	for _, in := range []string{"mailto:a@b.c", "javascript:alert(1)", "ftp://x/y", "tel:+100", "data:text/plain,hi"} {
		if _, err := Normalize(in, nil); !errors.Is(err, ErrUnsupportedScheme) {
			t.Errorf("Normalize(%q) err = %v, want ErrUnsupportedScheme", in, err)
		}
	}
	if _, err := Normalize("http:///nohost", nil); !errors.Is(err, ErrNoHost) {
		t.Errorf("no host: %v", err)
	}
	if _, err := Normalize("relative/without/base", nil); err == nil {
		t.Error("relative URL without a base must fail")
	}
	if _, err := Normalize("http://bad host/", nil); err == nil {
		t.Error("unparsable URL must fail")
	}
}

func TestNormalizeIsIdempotent(t *testing.T) {
	for _, in := range []string{"http://A.com:80/x/../y?b=1&a=2#f", "https://b.org/%7e/", "http://c.net"} {
		once, _ := Normalize(in, nil)
		twice, _ := Normalize(once, nil)
		if once != twice {
			t.Errorf("not idempotent: %q -> %q -> %q", in, once, twice)
		}
	}
}

func TestHostOf(t *testing.T) {
	if h := HostOf("http://example.com:8080/a"); h != "example.com:8080" {
		t.Fatal(h)
	}
	if h := HostOf("::"); h != "" {
		t.Fatal(h)
	}
}

func TestSeenSetIsAtomicUnderConcurrency(t *testing.T) {
	s := NewSeenSet()
	var wg sync.WaitGroup
	var mu sync.Mutex
	wins := 0
	for i := 0; i < 50; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if s.Add("http://x/") {
				mu.Lock()
				wins++
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	if wins != 1 || s.Len() != 1 || !s.Contains("http://x/") || s.Contains("http://y/") {
		t.Fatalf("wins=%d len=%d", wins, s.Len())
	}
}

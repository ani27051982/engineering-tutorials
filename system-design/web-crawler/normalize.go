// URL normalisation into one canonical form for crawl identity, plus host
// extraction and a concurrency-safe set of seen URLs.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"errors"
	"fmt"
	"net/url"
	"sort"
	"strings"
	"sync"
)

// ErrUnsupportedScheme is returned by Normalize for links the crawler cannot
// fetch (mailto:, javascript:, ftp:, tel:, data:).
var ErrUnsupportedScheme = errors.New("unsupported scheme")

// ErrNoHost is returned by Normalize for an absolute URL without a host.
var ErrNoHost = errors.New("url has no host")

// Normalize turns a link as written in a page into the one canonical string
// the crawler uses as its identity, so the same page reached through
// different spellings is fetched once. base, if not nil, resolves relative
// links (pass the page's URL, or its <base href>).
//
// The rules, each of which removes a real source of duplicate fetches:
//
//   - resolve against base and remove "." and ".." path segments;
//   - only http and https; scheme and host lower case, trailing dot dropped;
//   - default ports removed (http :80, https :443);
//   - the fragment is dropped (#team is the same document);
//   - user info is dropped (never keep credentials in the frontier);
//   - percent-encoding normalised: unreserved characters decoded, hex upper case;
//   - an empty path becomes "/";
//   - spaces, quotes, angle brackets and non-ASCII characters in the query
//     are percent-encoded, as a browser does before it sends them;
//   - query parameters sorted, tracking parameters (utm_*) removed, and an
//     empty "?" removed.
//
// Normalisation must not change which resource a server returns, so it never
// lower-cases the path or drops non-tracking parameters: /About and /about
// can be different pages.
func Normalize(raw string, base *url.URL) (string, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil {
		return "", err
	}
	if base != nil {
		u = base.ResolveReference(u)
	}
	scheme := strings.ToLower(u.Scheme)
	if scheme != "http" && scheme != "https" {
		return "", fmt.Errorf("%w: %q", ErrUnsupportedScheme, u.Scheme)
	}
	host := strings.TrimSuffix(strings.ToLower(u.Hostname()), ".")
	if host == "" {
		return "", ErrNoHost
	}
	if strings.Contains(host, ":") { // an IPv6 literal keeps its brackets
		host = "[" + host + "]"
	}
	if port := u.Port(); port != "" && !(scheme == "http" && port == "80") && !(scheme == "https" && port == "443") {
		host += ":" + port
	}

	p := normalizePercent(u.EscapedPath())
	if p == "" {
		p = "/"
	}
	// ResolveReference already cleans relative links; an absolute link like
	// http://h/a/../b still needs it.
	if strings.Contains(p, "/.") {
		p = removeDotSegments(p)
	}

	out := scheme + "://" + host + p
	if q := normalizeQuery(u.RawQuery); q != "" {
		out += "?" + q
	}
	return out, nil
}

// removeDotSegments resolves "." and ".." in an absolute path (RFC 3986
// section 5.2.4). It is not path.Clean, which also joins double slashes and
// drops a trailing one: /a//b and /a/b, /blog/ and /blog can be different
// pages.
func removeDotSegments(p string) string {
	segs := strings.Split(p[1:], "/")
	out := make([]string, 0, len(segs))
	for i, s := range segs {
		last := i == len(segs)-1
		switch s {
		case ".", "..":
			if s == ".." && len(out) > 0 {
				out = out[:len(out)-1]
			}
			if last {
				out = append(out, "") // /a/. and /a/b/.. are the directory /a/
			}
		default:
			out = append(out, s)
		}
	}
	return "/" + strings.Join(out, "/")
}

// normalizeQuery sorts parameters by name then value and drops utm_*
// tracking parameters. Sorting is stable, so repeated names keep a fixed order.
func normalizeQuery(raw string) string {
	if raw == "" {
		return ""
	}
	parts := strings.Split(raw, "&")
	kept := parts[:0]
	for _, p := range parts {
		if p == "" {
			continue
		}
		p = escapeUnsafe(p)
		name := p
		if i := strings.IndexByte(p, '='); i >= 0 {
			name = p[:i]
		}
		if strings.HasPrefix(strings.ToLower(name), "utm_") {
			continue
		}
		kept = append(kept, normalizePercent(p))
	}
	sort.SliceStable(kept, func(i, j int) bool { return kept[i] < kept[j] })
	return strings.Join(kept, "&")
}

// escapeUnsafe percent-encodes what may not stand in a URL as it is: spaces,
// control and non-ASCII bytes, quotes and angle brackets. A space left in
// the query would end the request line early, and the server would answer
// 400.
func escapeUnsafe(s string) string {
	const upperHex = "0123456789ABCDEF"
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if c := s[i]; c <= ' ' || c >= 0x7f || c == '"' || c == '<' || c == '>' {
			b.WriteByte('%')
			b.WriteByte(upperHex[c>>4])
			b.WriteByte(upperHex[c&15])
		} else {
			b.WriteByte(c)
		}
	}
	return b.String()
}

// normalizePercent decodes percent-escapes of unreserved characters
// (RFC 3986 section 2.3: letters, digits, - . _ ~) and upper-cases the hex of
// every other escape, so %7e, %7E and ~ all become ~ and %2f becomes %2F.
func normalizePercent(s string) string {
	if !strings.Contains(s, "%") {
		return s
	}
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if s[i] == '%' && i+2 < len(s) && isHex(s[i+1]) && isHex(s[i+2]) {
			c := unhex(s[i+1])<<4 | unhex(s[i+2])
			if isUnreserved(c) {
				b.WriteByte(c)
			} else {
				b.WriteByte('%')
				b.WriteString(strings.ToUpper(s[i+1 : i+3]))
			}
			i += 2
			continue
		}
		b.WriteByte(s[i])
	}
	return b.String()
}

func isHex(c byte) bool {
	return '0' <= c && c <= '9' || 'a' <= c && c <= 'f' || 'A' <= c && c <= 'F'
}

func unhex(c byte) byte {
	switch {
	case '0' <= c && c <= '9':
		return c - '0'
	case 'a' <= c && c <= 'f':
		return c - 'a' + 10
	default:
		return c - 'A' + 10
	}
}

func isUnreserved(c byte) bool {
	return 'a' <= c && c <= 'z' || 'A' <= c && c <= 'Z' || '0' <= c && c <= '9' ||
		c == '-' || c == '.' || c == '_' || c == '~'
}

// HostOf returns the host (with a non-default port) of a normalised URL.
// The frontier keys its politeness queues by this value.
func HostOf(normalized string) string {
	u, err := url.Parse(normalized)
	if err != nil {
		return ""
	}
	return u.Host
}

// SeenSet remembers every URL the crawler has already accepted, so each is
// fetched at most once even when thousands of pages link to it. It is safe
// for concurrent use.
//
// A map is exact and fine for a tutorial-sized crawl. At web scale (billions
// of URLs) crawlers use a Bloom filter in memory in front of a disk-backed
// set: a false positive only skips a URL, which is acceptable.
type SeenSet struct {
	mu   sync.Mutex
	urls map[string]struct{}
}

// NewSeenSet returns an empty set.
func NewSeenSet() *SeenSet { return &SeenSet{urls: map[string]struct{}{}} }

// Add records u and reports whether it was new. Checking and inserting under
// one lock is what makes it safe: a separate Contains then Add would let two
// workers both enqueue the same URL.
func (s *SeenSet) Add(u string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.urls[u]; ok {
		return false
	}
	s.urls[u] = struct{}{}
	return true
}

// Contains reports whether u was added before.
func (s *SeenSet) Contains(u string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, ok := s.urls[u]
	return ok
}

// Len is the number of distinct URLs seen.
func (s *SeenSet) Len() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.urls)
}

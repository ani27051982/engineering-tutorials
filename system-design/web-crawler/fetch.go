// Fetcher interface with a real HTTP fetcher and an in-process handler fetcher,
// both reporting redirects instead of following them and capping body size.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"time"
)

// Response is what a Fetcher returns for one URL.
type Response struct {
	// URL is the URL that was fetched.
	URL    string
	Status int
	// Location is the absolute target of a redirect (301, 302, 303, 307 or
	// 308 with a Location header), "" for every other answer.
	Location    string
	ContentType string
	Body        []byte
	// Validators the server sent (ETag, Last-Modified), kept with the
	// page so the next visit can be a conditional GET.
	ETag         string
	LastModified string
	// RetryAfter is the raw Retry-After header of a 429 or 503 (read it
	// with ParseRetryAfter).
	RetryAfter string
}

// Validators are what a crawler stored from the last visit of a page. A
// conditional GET sends them back (If-None-Match, If-Modified-Since); an
// unchanged page then answers 304 Not Modified with no body, which is
// where most of a recrawl's bandwidth is saved.
type Validators struct {
	ETag         string
	LastModified string
}

// ConditionalFetcher is a Fetcher that can send a conditional GET. Both
// fetchers in this file implement it.
type ConditionalFetcher interface {
	Fetcher
	FetchIf(ctx context.Context, rawURL string, v Validators) (*Response, error)
}

func setValidators(h http.Header, v Validators) {
	if v.ETag != "" {
		h.Set("If-None-Match", v.ETag)
	}
	if v.LastModified != "" {
		h.Set("If-Modified-Since", v.LastModified)
	}
}

// Fetcher downloads one URL. The crawler only talks to the network through
// this interface, so tests can serve a whole site from memory.
//
// A Fetcher must not follow redirects: it returns the 3xx with Location set.
// The target may be another host, a path that robots.txt forbids or a page
// already crawled, and only the coordinator can check that and wait out the
// target host's crawl delay.
type Fetcher interface {
	Fetch(ctx context.Context, rawURL string) (*Response, error)
}

// ErrTooManyRedirects ends a redirect chain longer than MaxRedirects. (A
// loop such as a -> b -> a ends earlier, at the seen set.)
var ErrTooManyRedirects = errors.New("too many redirects")

// MaxRedirects is how many redirects in a row the crawler follows from one
// URL before giving up.
const MaxRedirects = 5

// isRedirect reports whether status sends the client to its Location.
func isRedirect(status int) bool {
	switch status {
	case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther,
		http.StatusTemporaryRedirect, http.StatusPermanentRedirect:
		return true
	}
	return false
}

// redirectTarget resolves the Location header of a redirect against the URL
// that answered it ("" when the answer is not a redirect or names no target).
func redirectTarget(from *url.URL, status int, location string) (string, error) {
	if !isRedirect(status) || location == "" {
		return "", nil
	}
	to, err := from.Parse(location)
	if err != nil {
		return "", err
	}
	return to.String(), nil
}

// DefaultMaxBodyBytes caps how much of a page is read (1 MiB). A crawler
// must never trust a server to send a sane amount: one endless response
// would otherwise eat a worker and its memory.
const DefaultMaxBodyBytes = 1 << 20

// HTTPFetcher fetches over real HTTP with net/http.
type HTTPFetcher struct {
	Client       *http.Client // nil: a client with a 10 s timeout
	UserAgent    string       // sent on every request, so sites can identify (and block) the bot
	MaxBodyBytes int64        // 0: DefaultMaxBodyBytes
}

// Fetch implements Fetcher. A redirect is returned, not followed.
func (f *HTTPFetcher) Fetch(ctx context.Context, rawURL string) (*Response, error) {
	return f.FetchIf(ctx, rawURL, Validators{})
}

// FetchIf implements ConditionalFetcher.
func (f *HTTPFetcher) FetchIf(ctx context.Context, rawURL string, v Validators) (*Response, error) {
	client := f.Client
	if client == nil {
		client = &http.Client{Timeout: 10 * time.Second}
	}
	c := *client
	c.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	if f.UserAgent != "" {
		req.Header.Set("User-Agent", f.UserAgent)
	}
	setValidators(req.Header, v)
	if id := RequestID(ctx); id != "" {
		req.Header.Set("X-Request-Id", id)
	}
	resp, err := c.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	limit := f.MaxBodyBytes
	if limit <= 0 {
		limit = DefaultMaxBodyBytes
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, limit))
	if err != nil {
		return nil, err
	}
	loc, err := redirectTarget(resp.Request.URL, resp.StatusCode, resp.Header.Get("Location"))
	if err != nil {
		return nil, err
	}
	return &Response{URL: rawURL, Status: resp.StatusCode, Location: loc,
		ContentType: resp.Header.Get("Content-Type"), Body: body,
		ETag: resp.Header.Get("ETag"), LastModified: resp.Header.Get("Last-Modified"),
		RetryAfter: resp.Header.Get("Retry-After")}, nil
}

// HandlerFetcher serves requests from http.Handlers in the same process,
// with no network: Hosts maps a host ("site.test") to its handler. The
// golden files use it so their URLs do not contain a random port.
type HandlerFetcher struct {
	Hosts     map[string]http.Handler
	UserAgent string
}

// Fetch implements Fetcher; like HTTPFetcher it returns a redirect as it is.
func (f *HandlerFetcher) Fetch(ctx context.Context, rawURL string) (*Response, error) {
	return f.FetchIf(ctx, rawURL, Validators{})
}

// FetchIf implements ConditionalFetcher.
func (f *HandlerFetcher) FetchIf(ctx context.Context, rawURL string, v Validators) (*Response, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	u, err := url.Parse(rawURL)
	if err != nil {
		return nil, err
	}
	h, ok := f.Hosts[u.Host]
	if !ok {
		return nil, fmt.Errorf("no such host %q", u.Host)
	}
	req := httptest.NewRequest(http.MethodGet, rawURL, nil).WithContext(ctx)
	if f.UserAgent != "" {
		req.Header.Set("User-Agent", f.UserAgent)
	}
	setValidators(req.Header, v)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	hd := rec.Header()
	loc, err := redirectTarget(u, rec.Code, hd.Get("Location"))
	if err != nil {
		return nil, err
	}
	return &Response{URL: rawURL, Status: rec.Code, Location: loc, ContentType: hd.Get("Content-Type"),
		Body: rec.Body.Bytes(), ETag: hd.Get("ETag"), LastModified: hd.Get("Last-Modified"),
		RetryAfter: hd.Get("Retry-After")}, nil
}

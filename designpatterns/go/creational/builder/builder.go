// Package builder shows the Builder pattern: an HTTPRequest has one required
// field (the URL), several optional ones and rules that span fields (a GET has
// no body). A fluent RequestBuilder collects the parts step by step and
// Build validates them all at once, returning either a complete, immutable
// request or an error. Callers can never hold a half-valid request.
//
// Author: Animesh Kumar Dubey
package builder

import (
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"time"
)

// Sentinel errors returned by Build. Several may apply at once; Build joins
// them with errors.Join so the caller sees every problem, not just the first.
var (
	ErrMissingURL      = errors.New("builder: url is required")
	ErrInvalidURL      = errors.New("builder: url must be absolute http(s)")
	ErrInvalidMethod   = errors.New("builder: unsupported method")
	ErrBodyNotAllowed  = errors.New("builder: GET or HEAD request cannot have a body")
	ErrInvalidTimeout  = errors.New("builder: timeout must be positive")
	ErrEmptyHeaderName = errors.New("builder: header name is empty")
)

// DefaultTimeout is used when the caller does not set one.
const DefaultTimeout = 30 * time.Second

// supportedMethods is the allow-list checked by Build.
var supportedMethods = map[string]bool{
	http.MethodGet: true, http.MethodPost: true, http.MethodPut: true,
	http.MethodPatch: true, http.MethodDelete: true, http.MethodHead: true,
}

// HTTPRequest is the immutable product. Fields are unexported and getters
// return copies, so nothing can change a request after Build validated it.
type HTTPRequest struct {
	method  string
	url     string
	headers map[string]string
	query   url.Values
	body    string
	timeout time.Duration
}

// Method returns the HTTP method, e.g. "GET".
func (r HTTPRequest) Method() string { return r.method }

// URL returns the base URL without the query string.
func (r HTTPRequest) URL() string { return r.url }

// Body returns the request body ("" when there is none).
func (r HTTPRequest) Body() string { return r.body }

// Timeout returns the request timeout.
func (r HTTPRequest) Timeout() time.Duration { return r.timeout }

// Header returns one header by its canonical or non-canonical name.
func (r HTTPRequest) Header(name string) string {
	return r.headers[http.CanonicalHeaderKey(name)]
}

// Headers returns a copy of all headers (canonical names).
func (r HTTPRequest) Headers() map[string]string {
	out := make(map[string]string, len(r.headers))
	for k, v := range r.headers {
		out[k] = v
	}
	return out
}

// FullURL returns the URL with the query string added, after an existing query
// and before a #fragment (a client never sends the fragment). Parameters are
// sorted by key (url.Values.Encode does that), so the result is stable.
func (r HTTPRequest) FullURL() string {
	if len(r.query) == 0 {
		return r.url
	}
	base, fragment, hasFragment := strings.Cut(r.url, "#")
	sep := "?"
	if strings.Contains(base, "?") {
		sep = "&"
	}
	full := base + sep + r.query.Encode()
	if hasFragment {
		full += "#" + fragment
	}
	return full
}

// String renders the request like the first lines of an HTTP message.
func (r HTTPRequest) String() string {
	var b strings.Builder
	fmt.Fprintf(&b, "%s %s", r.method, r.FullURL())
	names := make([]string, 0, len(r.headers))
	for k := range r.headers {
		names = append(names, k)
	}
	sort.Strings(names)
	for _, k := range names {
		fmt.Fprintf(&b, "\n%s: %s", k, r.headers[k])
	}
	return b.String()
}

// RequestBuilder accumulates request parts. Each setter returns the builder
// so calls chain. Builders are cheap; make a new one per request.
type RequestBuilder struct {
	req        HTTPRequest
	headerErrs []error
}

// NewRequest starts a builder with method GET and DefaultTimeout.
func NewRequest() *RequestBuilder {
	return &RequestBuilder{req: HTTPRequest{
		method:  http.MethodGet,
		headers: map[string]string{},
		query:   url.Values{},
		timeout: DefaultTimeout,
	}}
}

// Method sets the HTTP method; it is upper-cased so "post" works.
func (b *RequestBuilder) Method(m string) *RequestBuilder {
	b.req.method = strings.ToUpper(m)
	return b
}

// URL sets the required base URL (scheme and host, optional path).
func (b *RequestBuilder) URL(u string) *RequestBuilder {
	b.req.url = u
	return b
}

// Header sets a header; a later call with the same name replaces it.
func (b *RequestBuilder) Header(name, value string) *RequestBuilder {
	if strings.TrimSpace(name) == "" {
		// Remember the error and report it from Build, which keeps the
		// fluent chain free of error checks.
		b.headerErrs = append(b.headerErrs, ErrEmptyHeaderName)
		return b
	}
	b.req.headers[http.CanonicalHeaderKey(name)] = value
	return b
}

// Query adds a query parameter. Repeated keys are kept (?tag=a&tag=b).
func (b *RequestBuilder) Query(key, value string) *RequestBuilder {
	b.req.query.Add(key, value)
	return b
}

// Body sets the request body.
func (b *RequestBuilder) Body(body string) *RequestBuilder {
	b.req.body = body
	return b
}

// Timeout sets the request timeout.
func (b *RequestBuilder) Timeout(d time.Duration) *RequestBuilder {
	b.req.timeout = d
	return b
}

// Build validates every rule and returns a copy of the request. The builder
// stays usable: calling Build twice gives two independent requests.
func (b *RequestBuilder) Build() (HTTPRequest, error) {
	errs := append([]error(nil), b.headerErrs...)
	r := b.req
	if r.url == "" {
		errs = append(errs, ErrMissingURL)
	} else if u, err := url.Parse(r.url); err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		errs = append(errs, fmt.Errorf("%w: %q", ErrInvalidURL, r.url))
	}
	if !supportedMethods[r.method] {
		errs = append(errs, fmt.Errorf("%w: %q", ErrInvalidMethod, r.method))
	}
	if (r.method == http.MethodGet || r.method == http.MethodHead) && r.body != "" {
		errs = append(errs, ErrBodyNotAllowed)
	}
	if r.timeout <= 0 {
		errs = append(errs, ErrInvalidTimeout)
	}
	if len(errs) > 0 {
		return HTTPRequest{}, errors.Join(errs...)
	}
	// Deep-copy the maps: the builder may be reused and must not be able
	// to reach into a request it already handed out.
	out := r
	out.headers = r.Headers()
	out.query = make(url.Values, len(r.query))
	for k, v := range r.query {
		out.query[k] = append([]string(nil), v...)
	}
	return out, nil
}

// Calls between servers. The gateway signs every call it forwards, and the
// check and write servers accept nothing else, so nobody who reaches their
// ports can skip the login check. The signature covers the server it is
// for, the method, the path, the body, the app, the time left and a number
// that is used once.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Headers between the servers.
const (
	HeaderRequestID = "X-Request-Id"
	headerApp       = "X-App"
	headerTarget    = "X-Target"    // the server that the call is for
	headerBudget    = "X-Budget-Ms" // time left for this call
	headerSentAt    = "X-Sent-At"
	headerNonce     = "X-Nonce"
	headerSignature = "X-Gateway-Signature"
)

// maxBody is the largest request body, at the gateway and behind it.
const maxBody = 64 << 10

// hopWindow is how old a signed call may be. Within it, each server accepts
// a nonce once.
const hopWindow = 10 * time.Second

// Hop signs and verifies calls between servers.
type Hop struct {
	// Name is the server that this Hop verifies for. A call that was signed
	// for another one is refused: that one's list of numbers is not here, so
	// a recorded call would work once more on every server.
	Name  string
	ring  *KeyRing
	clock Clock

	mu     sync.Mutex
	seen   map[string]time.Time
	pruned time.Time
}

// NewHop creates a signer and verifier. Every server needs its own, because
// each remembers the nonces that it has seen.
func NewHop(ring *KeyRing, clock Clock) *Hop {
	return &Hop{ring: ring, clock: clock, seen: map[string]time.Time{}}
}

func hopText(r *http.Request, body []byte) string {
	sum := sha256.Sum256(body)
	return strings.Join([]string{r.Header.Get(headerTarget), r.Method, r.URL.RequestURI(), hex.EncodeToString(sum[:]), r.Header.Get(headerApp),
		r.Header.Get(headerBudget), r.Header.Get(headerSentAt), r.Header.Get(headerNonce), r.Header.Get(HeaderRequestID)}, "\n")
}

// signFor is Sign for a call to the server with that name.
func (h *Hop) signFor(name string, r *http.Request, body []byte, app string, budget time.Duration) {
	r.Header.Set(headerTarget, name)
	h.Sign(r, body, app, budget)
}

// Sign adds the headers for a call on behalf of app with budget left.
func (h *Hop) Sign(r *http.Request, body []byte, app string, budget time.Duration) {
	r.Header.Set(headerApp, app)
	// The time left, not the time of the deadline: clocks may differ.
	r.Header.Set(headerBudget, strconv.FormatInt(budget.Milliseconds(), 10))
	r.Header.Set(headerSentAt, strconv.FormatInt(h.clock.Now().UnixMilli(), 10))
	r.Header.Set(headerNonce, hex.EncodeToString(RandomSecret()[:12]))
	r.Header.Set(headerSignature, h.ring.Sign(digest(hopText(r, body))))
}

func digest(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

// Verify checks a call and returns its app and the time it has left.
func (h *Hop) Verify(r *http.Request, body []byte) (app string, budget time.Duration, err error) {
	got, err := h.ring.Open(r.Header.Get(headerSignature))
	if err != nil || !hmac.Equal([]byte(got), []byte(digest(hopText(r, body)))) {
		return "", 0, fmt.Errorf("%w: bad signature", ErrUnsigned)
	}
	if r.Header.Get(headerTarget) != h.Name {
		return "", 0, fmt.Errorf("%w: signed for another server", ErrUnsigned)
	}
	// Both numbers were written by Sign, or the signature would not match.
	sent, _ := strconv.ParseInt(r.Header.Get(headerSentAt), 10, 64)
	left, _ := strconv.ParseInt(r.Header.Get(headerBudget), 10, 64)
	if age := h.clock.Now().Sub(time.UnixMilli(sent)); age > hopWindow || age < -hopWindow {
		return "", 0, fmt.Errorf("%w: sent too long ago", ErrUnsigned)
	}
	if !h.fresh(r.Header.Get(headerNonce)) {
		return "", 0, fmt.Errorf("%w: seen before", ErrUnsigned)
	}
	return r.Header.Get(headerApp), time.Duration(left) * time.Millisecond, nil
}

// fresh remembers the nonce and reports whether it is new. Without this, a
// recorded "add bob" could be sent again right after bob was removed.
func (h *Hop) fresh(nonce string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	now := h.clock.Now()
	if now.Sub(h.pruned) > hopWindow {
		h.pruned = now
		for n, at := range h.seen {
			// A call may be dated up to one window ahead and be valid for one
			// more, so a nonce is kept for two.
			if now.Sub(at) > 2*hopWindow {
				delete(h.seen, n)
			}
		}
	}
	if _, ok := h.seen[nonce]; ok {
		return false
	}
	h.seen[nonce] = now
	return true
}

// call is a verified request inside a check or write server.
type call struct {
	app  string
	id   string
	body []byte
	req  *http.Request
}

// handle wraps an endpoint of a check or write server: read the body, verify
// the signature, set the deadline that the gateway passed on, write the
// answer or the error as JSON.
func (h *Hop) handle(clock Clock, f func(ctx context.Context, c call) (any, error)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		body, err := readBody(w, r)
		if err != nil {
			writeError(w, err, r.Header.Get(HeaderRequestID))
			return
		}
		app, budget, err := h.Verify(r, body)
		if err != nil {
			writeError(w, err, "")
			return
		}
		ctx, cancel := clock.WithTimeout(r.Context(), budget)
		defer cancel()
		id := r.Header.Get(HeaderRequestID)
		out, err := f(ctx, call{app, id, body, r})
		if err != nil {
			writeError(w, err, id)
			return
		}
		writeJSON(w, http.StatusOK, out)
	}
}

// The time limits of every server here. Without them a client that has not
// even logged in could hold a connection for ever, by sending one byte of a
// body, or by not reading an answer.
const (
	readHeader = 5 * time.Second
	readAll    = 15 * time.Second // more than the longest watch, which waits 10 s
	writeAll   = 30 * time.Second // from the end of the header to the end of the answer
	idleServer = 90 * time.Second
	idleClient = 60 * time.Second // the gateway gives up a quiet connection before the server does
)

// NewHTTPServer returns a server for h with those limits.
func NewHTTPServer(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: readHeader, ReadTimeout: readAll, WriteTimeout: writeAll, IdleTimeout: idleServer}
}

func readBody(w http.ResponseWriter, r *http.Request) ([]byte, error) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBody))
	var big *http.MaxBytesError
	if errors.As(err, &big) {
		return nil, ErrTooLarge
	}
	if err != nil {
		return nil, fmt.Errorf("%w: the body could not be read", ErrBadRequest)
	}
	return body, nil
}

// decode reads one JSON object and refuses unknown fields: a misspelt
// "tokn" must not silently turn into a check without a token.
func decode(body []byte, into any) error {
	d := json.NewDecoder(bytes.NewReader(body))
	d.DisallowUnknownFields()
	err := d.Decode(into)
	var own *Error
	switch {
	case errors.As(err, &own):
		return err
	case err != nil:
		return fmt.Errorf("%w: %v", ErrBadRequest, err)
	}
	// Nothing may follow. More does not see a closing bracket, so try to
	// read on.
	if _, err := d.Token(); err != io.EOF {
		return fmt.Errorf("%w: something follows the JSON value", ErrBadRequest)
	}
	return nil
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	e := json.NewEncoder(w)
	e.SetEscapeHTML(false)
	_ = e.Encode(v) // the client is gone; there is nobody to tell
}

// Refusal is the body of every call to the API that did not end in a 200. It
// always says allowed: false, so that a client that forgets to look at the
// status still keeps the door shut.
type Refusal struct {
	Allowed   bool   `json:"allowed"`
	Reason    string `json:"reason"`
	Error     string `json:"error"`
	RequestID string `json:"request_id,omitempty"`
}

func writeError(w http.ResponseWriter, err error, id string) {
	e := Classify(err)
	text := err.Error()
	if e == errInternal || e == ErrLogin || e == ErrUnsigned {
		text = e.Text // details of these are for the log only
	}
	if e.Status == http.StatusServiceUnavailable || e.Status == http.StatusTooManyRequests {
		w.Header().Set("Retry-After", "1")
	}
	writeJSON(w, e.Status, Refusal{Reason: e.Reason, Error: text, RequestID: id})
}

// Calls between the parts of the system. Cells accept only what a router or
// the control plane has signed, so nobody who reaches a cell's port can skip
// the login or name another customer. The signature covers the method, the
// path, the body, the receiver, the customer, the epoch and the time. It is
// good for ten seconds and for one cell only.
//
// There is no list of numbers that were used before, as in the permission
// service lesson. A repeated call does no harm here: an order carries an
// idempotency key and a mover's command carries a token.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// Headers between the parts.
const (
	headerRequestID = "X-Request-Id"
	headerCustomer  = "X-Customer"
	headerEpoch     = "X-Epoch"
	headerTo        = "X-To"
	headerSentAt    = "X-Sent-At"
	headerSignature = "X-Signature"
	// The key travels under another name inside. Go's HTTP client sends a
	// request that broke in the middle again by itself if it has a header
	// called Idempotency-Key, and a request that kills servers must not be
	// sent twice.
	headerClientKey = "X-Client-Key"
)

// hopWindow is how far the sender's time may be from the receiver's.
const hopWindow = 10 * time.Second

// signer signs and verifies calls for one purpose.
type signer struct {
	ring  *KeyRing
	clock Clock
}

func hopText(r *http.Request, body []byte) string {
	sum := sha256.Sum256(body)
	h := r.Header
	return hexSum([]byte(strings.Join([]string{r.Method, r.URL.RequestURI(), hex.EncodeToString(sum[:]), h.Get(headerTo), h.Get(headerCustomer),
		h.Get(headerEpoch), h.Get(headerSentAt), h.Get(headerRequestID), h.Get(headerClientKey)}, "\n")))
}

func hexSum(b []byte) string {
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// sign adds the headers for a call to the part named to.
func (s signer) sign(r *http.Request, body []byte, to string) {
	r.Header.Set(headerTo, to)
	r.Header.Set(headerSentAt, strconv.FormatInt(s.clock.Now().UnixMilli(), 10))
	r.Header.Set(headerSignature, s.ring.Sign(hopText(r, body)))
}

// verify checks a call that reached the part named me.
func (s signer) verify(r *http.Request, body []byte, me string) error {
	got, err := s.ring.Open(r.Header.Get(headerSignature))
	if err != nil || got != hopText(r, body) || r.Header.Get(headerTo) != me {
		return fmt.Errorf("%w: bad signature", ErrUnsigned)
	}
	sent, _ := strconv.ParseInt(r.Header.Get(headerSentAt), 10, 64) // written by sign, or the signature would not match
	if age := s.clock.Now().Sub(time.UnixMilli(sent)); age > hopWindow || age < -hopWindow {
		return fmt.Errorf("%w: too old", ErrUnsigned)
	}
	return nil
}

// Refusal is the body of every answer that is not a success.
type Refusal struct {
	Reason    string `json:"reason"`
	Error     string `json:"error"`
	RequestID string `json:"request_id,omitempty"`
	// Cell and Epoch are set for a customer that has moved. The router uses
	// them and does not pass them on.
	Cell  string `json:"cell,omitempty"`
	Epoch uint64 `json:"epoch,omitempty"`
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	e := json.NewEncoder(w)
	e.SetEscapeHTML(false)
	_ = e.Encode(v) // the caller is gone; there is nobody to tell
}

func writeError(w http.ResponseWriter, err error, id string) {
	e := ReasonOf(err)
	out := Refusal{Reason: e.Reason, Error: err.Error(), RequestID: id}
	if e == ErrInternal || e == ErrLogin || e == ErrUnsigned {
		out.Error = e.Text // the details of these are for the log only
	}
	var moved *movedError
	if errors.As(err, &moved) {
		out.Cell, out.Epoch = moved.to, moved.epoch
	}
	if e.Status == http.StatusServiceUnavailable || e.Status == http.StatusTooManyRequests {
		w.Header().Set("Retry-After", "1")
	}
	writeJSON(w, e.Status, out)
}

// refused turns the body of a refusal back into the error it was made from.
func refused(body []byte) error {
	var r Refusal
	if json.Unmarshal(body, &r) != nil || reasons[r.Reason] == nil {
		return fmt.Errorf("%w: unexpected answer", ErrInternal)
	}
	e := reasons[r.Reason]
	if e == ErrMoved {
		return &movedError{r.Cell, r.Epoch}
	}
	if more, ok := strings.CutPrefix(r.Error, e.Text); ok && more != "" {
		return fmt.Errorf("%w%s", e, more)
	}
	return e
}

func readBody(w http.ResponseWriter, r *http.Request, limit int64) ([]byte, error) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
	var big *http.MaxBytesError
	switch {
	case errors.As(err, &big):
		return nil, ErrTooLarge
	case err != nil:
		return nil, fmt.Errorf("%w: the body could not be read", ErrBadRequest)
	}
	return body, nil
}

// decode reads one JSON object and refuses fields it does not know. A field
// called "customer" in the body of an order is an attack or a mistake.
func decode(body []byte, into any) error {
	d := json.NewDecoder(bytes.NewReader(body))
	d.DisallowUnknownFields()
	if err := d.Decode(into); err != nil {
		return fmt.Errorf("%w: %v", ErrBadRequest, err)
	}
	// Not d.More(): it says no when a stray bracket follows.
	if _, err := d.Token(); err != io.EOF {
		return fmt.Errorf("%w: something follows the JSON object", ErrBadRequest)
	}
	return nil
}

// controlLimit is the largest body of a control call: one page of rows.
const controlLimit = 4 << 20

// controlHandler serves one operation of the control plane as a signed POST
// with JSON in both directions.
func controlHandler[Q, A any](s signer, me string, f func(ctx context.Context, q Q) (A, error)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		body, err := readBody(w, r, controlLimit)
		if err == nil {
			err = s.verify(r, body, me)
		}
		var q Q
		if err == nil {
			err = decode(body, &q)
		}
		var a A
		if err == nil {
			a, err = f(r.Context(), q)
		}
		if err != nil {
			writeError(w, err, "")
			return
		}
		writeJSON(w, http.StatusOK, a)
	}
}

// caller calls the operations of one part, the map store or a cell.
type caller struct {
	signer
	to        string
	urls      func() []string // servers of that part
	transport http.RoundTripper
	timeout   time.Duration
}

// controlCall sends one control call. The servers of a part are equal, so
// the next one is asked if the first does not take the connection. Any other
// failure is returned as ErrDeadline: the call may have been carried out.
func controlCall[A any](ctx context.Context, c caller, op string, q any) (a A, err error) {
	body, _ := json.Marshal(q) // plain structs of numbers and text
	ctx, cancel := c.clock.WithTimeout(ctx, c.timeout)
	defer cancel()
	for _, base := range c.urls() {
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, base+"/control/"+op, bytes.NewReader(body))
		if err != nil {
			return a, fmt.Errorf("%w: %v", ErrInternal, err)
		}
		c.sign(req, body, c.to)
		status, _, answer, err := send(c.transport, req)
		switch {
		case neverSent(err):
			continue
		case err != nil:
			return a, fmt.Errorf("%w: %s: %v", ErrDeadline, op, err)
		case status != http.StatusOK:
			return a, refused(answer)
		}
		if err := json.Unmarshal(answer, &a); err != nil {
			return a, fmt.Errorf("%w: %s: bad answer", ErrInternal, op)
		}
		return a, nil
	}
	return a, fmt.Errorf("%w: %s", ErrUnreachable, c.to)
}

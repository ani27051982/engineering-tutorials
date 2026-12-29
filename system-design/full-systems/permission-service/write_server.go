// The write server, in the main region: changes tuples, and streams the
// changes to apps that keep something of their own up to date.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"net/http"
	"sync/atomic"
	"time"
)

// maxChanges bounds one write.
const maxChanges = 500

// WriteServer serves writes and watches. It is safe for concurrent use.
type WriteServer struct {
	main    *Main
	clock   Clock
	tokens  *FreshnessTokens
	closing atomic.Bool
}

// NewWriteServer creates a write server on the main store.
func NewWriteServer(main *Main, clock Clock, tokens *FreshnessTokens) *WriteServer {
	return &WriteServer{main: main, clock: clock, tokens: tokens}
}

// EndWatches lets every watch that is waiting answer now, with the token to
// go on from. A server that stops calls it, or it would have to wait for
// them or cut them off.
func (s *WriteServer) EndWatches() { s.closing.Store(true) }

// WriteRequest is the body of a write. All of it happens at one version, or
// nothing does.
type WriteRequest struct {
	Add    []Tuple         `json:"add,omitempty"`
	Remove []Tuple         `json:"remove,omitempty"`
	If     WriteConditions `json:"if,omitempty"`
}

// WriteConditions must all hold when the write commits.
type WriteConditions struct {
	Exists    []Tuple     `json:"exists,omitempty"`
	Absent    []Tuple     `json:"absent,omitempty"`
	Unchanged []Unchanged `json:"unchanged,omitempty"`
}

// Unchanged asks that no tuple of Object has changed since the token was
// issued: read the tuples, decide, write, and fail if somebody was faster.
type Unchanged struct {
	Object Object `json:"object"`
	Since  string `json:"since"`
}

// types returns every object type that the request touches or asks about.
func (q WriteRequest) types() []string {
	var out []string
	for _, list := range [][]Tuple{q.Add, q.Remove, q.If.Exists, q.If.Absent} {
		for _, t := range list {
			out = append(out, t.Object.Type)
		}
	}
	for _, u := range q.If.Unchanged {
		out = append(out, u.Object.Type)
	}
	return out
}

// WriteResponse carries the token of the write. A check that sends it sees
// the change, in every region.
type WriteResponse struct {
	Token string `json:"token"`
}

// Write commits a request.
func (s *WriteServer) Write(ctx context.Context, q WriteRequest) (WriteResponse, error) {
	if n := len(q.Add) + len(q.Remove); n == 0 || n > maxChanges {
		return WriteResponse{}, fmt.Errorf("%w: a write has 1 to %d changes, not %d", ErrBadRequest, maxChanges, n)
	}
	var changes []Change
	for _, t := range q.Add {
		changes = append(changes, Change{Add: true, Tuple: t})
	}
	for _, t := range q.Remove {
		changes = append(changes, Change{Tuple: t})
	}
	var pre []Precondition
	for i := range q.If.Exists {
		pre = append(pre, Precondition{Exists: &q.If.Exists[i]})
	}
	for i := range q.If.Absent {
		pre = append(pre, Precondition{Absent: &q.If.Absent[i]})
	}
	for i, u := range q.If.Unchanged {
		since, err := s.tokens.Open(u.Since)
		if err != nil {
			return WriteResponse{}, err
		}
		pre = append(pre, Precondition{Unchanged: &q.If.Unchanged[i].Object, Since: since})
	}
	snap, err := s.main.Write(ctx, changes, pre)
	if err != nil {
		return WriteResponse{}, err
	}
	return WriteResponse{s.tokens.Issue(snap)}, nil
}

// WatchRequest asks for the changes after a token. Without one, the watch
// starts now.
type WatchRequest struct {
	Token  string   `json:"token,omitempty"`
	Types  []string `json:"types,omitempty"`   // object types; the gateway fills in what the app may see
	Limit  int      `json:"limit,omitempty"`   // commits per answer (100)
	WaitMs int      `json:"wait_ms,omitempty"` // wait this long for the first one
}

// Event is one commit, reduced to the types that were asked for.
type Event struct {
	At      time.Time `json:"at"`
	Changes []Change  `json:"changes"`
	Token   string    `json:"token"` // continue after this event
}

// WatchResponse is a batch of events, oldest first. Token continues after
// all of them, and moves on even if none was of the types asked for.
type WatchResponse struct {
	Events []Event `json:"events"`
	Token  string  `json:"token"`
}

const watchStep = 20 * time.Millisecond

// Watch returns the changes after the token, in commit order, without gaps.
func (s *WriteServer) Watch(ctx context.Context, q WatchRequest) (WatchResponse, error) {
	at, err := s.tokens.Open(q.Token)
	if err == nil && q.Token == "" {
		at, err = s.main.Head(ctx)
	}
	if err != nil {
		return WatchResponse{}, err
	}
	wanted := map[string]bool{}
	for _, t := range q.Types {
		wanted[t] = true
	}
	limit := q.Limit
	if limit <= 0 || limit > 100 {
		limit = 100
	}
	out := WatchResponse{Events: []Event{}}
	for waited := time.Duration(0); ; waited += watchStep {
		tail, err := s.main.Follow(at.Version, 0)
		if err != nil {
			return WatchResponse{}, err
		}
		for _, r := range tail.Records[:min(limit, len(tail.Records))] {
			at = Snapshot{r.Version, r.At}
			e := Event{At: r.At, Token: s.tokens.Issue(at)}
			for _, c := range r.Changes {
				if wanted[c.Tuple.Object.Type] {
					e.Changes = append(e.Changes, c)
				}
			}
			if len(e.Changes) > 0 {
				out.Events = append(out.Events, e)
			}
		}
		if len(out.Events) > 0 || s.closing.Load() || waited >= time.Duration(q.WaitMs)*time.Millisecond || s.clock.Sleep(ctx, watchStep) != nil {
			out.Token = s.tokens.Issue(at)
			return out, nil
		}
	}
}

// Handler serves the calls that the gateway forwards.
func (s *WriteServer) Handler(hop *Hop) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /v1/write", hop.handle(s.clock, func(ctx context.Context, c call) (any, error) {
		var q WriteRequest
		if err := decode(c.body, &q); err != nil {
			return nil, err
		}
		return s.Write(ctx, q)
	}))
	mux.HandleFunc("POST /v1/watch", hop.handle(s.clock, func(ctx context.Context, c call) (any, error) {
		var q WatchRequest
		if err := decode(c.body, &q); err != nil {
			return nil, err
		}
		return s.Watch(ctx, q)
	}))
	return mux
}

// The check server: picks the version for a check, answers it from the
// cache, the index and the store, falls back to an older cached answer
// while the store is down, and otherwise refuses. Every decision goes to
// the decision log.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"net/http"
	"sync"
	"time"
)

// CheckConfig tunes a check server. Zero values get the defaults shown.
type CheckConfig struct {
	Rounding    time.Duration // how long checks without a newer token share one version (0: always the newest)
	MaxStale    time.Duration // refuse rather than use permissions older than this (60 s)
	ReplicaWait time.Duration // longest wait for a replica that is almost there (50 ms)
	LocalRead   time.Duration // timeout of a read in the region (200 ms)
	MainRead    time.Duration // timeout of a read in the main region (600 ms)
	Failures    int           // failed reads in a row that open the breaker (5)
	OpenFor     time.Duration // how long the breaker stays open before a probe (2 s)
	HotReads    int           // lookups in one set at once before it is read whole (16)
	Answers     int           // questions in the answer cache (100,000)
	Tuples      int           // read results kept (100,000; negative: none)
	Limits      Limits        // DefaultLimits
	NoHedge     bool          // never send a second read request
	NoIndex     bool          // walk groups instead
	NoCache     bool          // keep no answers

	// The mistakes this lesson is about, to show what they do.
	BugIgnoreTokens  bool          // evaluate at the rounded version, whatever token was sent
	BugUnversioned   time.Duration // cache answers for this long without looking at their version
	BugNoSharedReads bool          // no lock table
}

func (c CheckConfig) withDefaults() CheckConfig {
	c.MaxStale = orDefault(c.MaxStale, time.Minute)
	c.ReplicaWait = orDefault(c.ReplicaWait, 50*time.Millisecond)
	c.LocalRead = orDefault(c.LocalRead, 200*time.Millisecond)
	c.MainRead = orDefault(c.MainRead, 600*time.Millisecond)
	c.Failures = orDefault(c.Failures, 5)
	c.OpenFor = orDefault(c.OpenFor, 2*time.Second)
	c.HotReads = orDefault(c.HotReads, 16)
	c.Answers = orDefault(c.Answers, 100000)
	c.Tuples = orDefault(c.Tuples, 100000)
	c.Limits = orDefault(c.Limits, DefaultLimits())
	return c
}

func orDefault[T comparable](v, def T) T {
	var zero T
	if v == zero {
		return def
	}
	return v
}

// Where an answer came from.
const (
	SourceCache = "cache"     // the answer cache, at the version of the check
	SourceOld   = "old-cache" // the answer cache, while the store does not answer
	SourceIndex = "index"     // evaluated, groups from the index
	SourceWalk  = "walk"      // evaluated, at least one group walked
	SourceStore = "store"     // evaluated without any group
)

// CheckServer answers checks in one region. It is safe for concurrent use.
type CheckServer struct {
	Name   string
	cfg    CheckConfig
	region *Region
	clock  Clock
	tokens *FreshnessTokens
	Store  *StoreClient
	Shared *LockTable
	Cache  *AnswerCache
	eval   *Evaluator
	log    *DecisionLog

	mu     sync.Mutex
	window Snapshot // the rounded version, chosen once per window
	slot   int64    // which window that was
}

// NewCheckServer creates a check server for region.
func NewCheckServer(name string, region *Region, schema *Schema, clock Clock, tokens *FreshnessTokens, log *DecisionLog, cfg CheckConfig) *CheckServer {
	cfg = cfg.withDefaults()
	s := &CheckServer{Name: name, cfg: cfg, region: region, clock: clock, tokens: tokens, log: log, slot: -1}
	var hedge *Hedge
	if !cfg.NoHedge {
		hedge = NewHedge(clock, 20*time.Millisecond)
	}
	s.Store = NewStoreClient(region, clock, cfg.ReplicaWait, NewBreaker(clock, cfg.Failures, cfg.OpenFor, cfg.LocalRead),
		NewBreaker(clock, cfg.Failures, cfg.OpenFor, cfg.MainRead), hedge)
	s.Shared = NewLockTable(s.Store, cfg.Tuples, cfg.HotReads)
	s.Shared.Off = cfg.BugNoSharedReads
	s.Cache = NewAnswerCache(clock, cfg.Answers)
	s.Cache.IgnoreVersion = cfg.BugUnversioned
	index, cache := region.Index, s.Cache
	if cfg.NoIndex {
		index = nil
	}
	if cfg.NoCache {
		cache = nil
	}
	s.eval = NewEvaluator(schema, s.Shared, index, cache, cfg.Limits)
	return s
}

// Decision is one line of the decision log: who asked what, what the answer
// was, and why.
type Decision struct {
	At        time.Time `json:"at"`
	RequestID string    `json:"request_id,omitempty"`
	App       string    `json:"app,omitempty"`
	Server    string    `json:"server"`
	Region    string    `json:"region"`
	Kind      string    `json:"kind"` // check or content-check
	Object    Object    `json:"object"`
	Relation  string    `json:"relation"`
	User      Object    `json:"user"`
	Allowed   bool      `json:"allowed"`
	Refused   string    `json:"refused,omitempty"` // the reason, if there is no answer
	Version   Version   `json:"version"`           // evaluated at
	Needed    Version   `json:"needed"`            // at least this, from the token
	Source    string    `json:"source,omitempty"`
	Why       []string  `json:"why,omitempty"`
	Work      Work      `json:"work"`

	snap Snapshot
}

// CheckRequest is the body of a check and a content check.
type CheckRequest struct {
	Object   Object `json:"object"`
	Relation string `json:"relation"`
	User     Object `json:"user"`
	Token    string `json:"token,omitempty"`
	Explain  bool   `json:"explain,omitempty"`
}

func (q CheckRequest) ask() Ask { return Ask{Subject{q.Object, q.Relation}, q.User} }

// rounded returns the version that checks without a newer token use now. It
// is what the region's replicas had when the current window began, and never
// goes back. All checks in the window share it, and so share answers.
//
// While the replicas do not answer, the last known version stays in use;
// its age is checked by snapshot.
func (s *CheckServer) rounded() (Snapshot, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	slot := s.slot + 1
	if s.cfg.Rounding > 0 {
		slot = s.clock.Now().UnixNano() / int64(s.cfg.Rounding)
	}
	if slot != s.slot {
		p, err := s.region.Position()
		switch {
		case err == nil && p.Version >= s.window.Version:
			s.window, s.slot = p, slot
		case err != nil && s.window.AsOf.IsZero():
			return Snapshot{}, err
		}
	}
	return s.window, nil
}

// snapshot picks the version of a check. needed comes from the token.
//
// This is the rule that everything else rests on: the result is never older
// than needed. Rounding may only choose among versions that are at least as
// new; if the rounded version is older than the token, the token's own
// version is used. Everybody who opens the same content sends the same
// token, so those checks still share answers.
func (s *CheckServer) snapshot(ctx context.Context, needed Snapshot) (Snapshot, error) {
	use, err := s.rounded()
	if err != nil || needed.Version > use.Version {
		use = needed
	}
	if s.clock.Now().Sub(use.AsOf) <= s.cfg.MaxStale {
		return use, nil
	}
	// This region has heard nothing for a while. Somebody who was removed in
	// the meantime must not keep access because of that.
	if !s.region.Home {
		return Snapshot{}, errBehind
	}
	head, err := s.Store.Head(ctx)
	if err != nil {
		return Snapshot{}, fmt.Errorf("%w: %v", ErrTooStale, err)
	}
	return head, nil
}

// Check answers whether the user has the relation to the object, at a
// version at least as new as the token.
//
// If this region does not have that version yet, or its replicas fail, an
// older answer from the cache will do as long as it is not older than the
// token. Otherwise the whole check is handed over to the main region, for
// one long round trip.
func (s *CheckServer) Check(ctx context.Context, q CheckRequest) (Decision, error) {
	d := s.decision("check", q)
	needed, err := s.tokens.Open(q.Token)
	if s.cfg.BugIgnoreTokens {
		needed = Snapshot{}
	}
	if err == nil {
		d.Needed = needed.Version
		var snap Snapshot
		if snap, err = s.snapshot(ctx, needed); err == nil {
			err = s.answer(ctx, &d, q.ask(), snap)
		}
		if err == errBehind || err != nil && Unavailable(err) {
			if a, ok := s.Cache.Newest(q.ask(), needed.Version); ok && s.clock.Now().Sub(a.Snap.AsOf) <= s.cfg.MaxStale {
				d.take(a, SourceOld)
				err = nil
			} else if !s.region.Home {
				return d, errBehind // the main region decides, and logs it
			}
		}
	}
	return s.finish(ctx, d, err)
}

// ContentCheck answers the same question at the newest version of all, just
// before an app saves new content. The app stores the token that comes with
// the answer next to the content. There is no fallback here: without the
// main region there is no newest version, and so no token.
func (s *CheckServer) ContentCheck(ctx context.Context, q CheckRequest) (Decision, error) {
	d := s.decision("content-check", q)
	head, err := s.Store.Head(ctx)
	if err == nil {
		d.Needed = head.Version
		err = s.answer(ctx, &d, q.ask(), head)
	}
	return s.finish(ctx, d, err)
}

func (s *CheckServer) decision(kind string, q CheckRequest) Decision {
	return Decision{At: s.clock.Now(), Server: s.Name, Region: s.region.Name, Kind: kind, Object: q.Object, Relation: q.Relation, User: q.User}
}

// take copies a complete answer into the decision. It is the only place
// that sets Allowed.
func (d *Decision) take(a Answer, source string) {
	d.Allowed, d.Version, d.Source, d.Why, d.snap = a.Allowed, a.Snap.Version, source, a.Why.Steps(), a.Snap
}

func (s *CheckServer) answer(ctx context.Context, d *Decision, q Ask, snap Snapshot) error {
	if _, err := s.eval.schema.Relation(q.Set.Type, q.Set.Relation); err != nil {
		return err
	}
	if !s.cfg.NoCache {
		if a, ok := s.Cache.Get(q, snap.Version); ok {
			d.take(a, SourceCache)
			return nil
		}
	}
	if err := s.mustHave(ctx, snap); err != nil {
		return err
	}
	a, work, err := s.eval.Check(ctx, snap, q)
	d.Work = work
	if err != nil {
		return err
	}
	source := SourceStore
	if work.Walked > 0 {
		source = SourceWalk
	} else if work.Index > 0 {
		source = SourceIndex
	}
	d.take(a, source)
	return nil
}

// mustHave makes sure that a check at snap can run in this region.
func (s *CheckServer) mustHave(ctx context.Context, snap Snapshot) error {
	if s.region.Home || s.Store.Has(ctx, snap.Version) {
		return nil
	}
	return errBehind
}

func (s *CheckServer) finish(ctx context.Context, d Decision, err error) (Decision, error) {
	if err != nil {
		d.Refused = Classify(err).Reason
	}
	if c, ok := ctx.Value(callKey{}).(call); ok {
		d.App, d.RequestID = c.app, c.id
	}
	s.log.Add(d)
	return d, err
}

type callKey struct{}

// CheckResponse is the answer to a check. Token is only set by a content
// check that says yes. Explain is only set when it was asked for.
type CheckResponse struct {
	Allowed bool         `json:"allowed"`
	Token   string       `json:"token,omitempty"`
	Explain *Explanation `json:"explain,omitempty"`
}

// Explanation says how an answer came about.
type Explanation struct {
	Server  string   `json:"server"`
	Region  string   `json:"region"`
	Version Version  `json:"version"`
	Source  string   `json:"source"`
	Why     []string `json:"why,omitempty"`
	Work    Work     `json:"work"`
}

func (s *CheckServer) response(d Decision, q CheckRequest) CheckResponse {
	r := CheckResponse{Allowed: d.Allowed}
	if q.Explain {
		r.Explain = &Explanation{d.Server, d.Region, d.Version, d.Source, d.Why, d.Work}
	}
	return r
}

// ReadRequest asks for the stored tuples of a set, or for its tree.
type ReadRequest struct {
	Object   Object `json:"object"`
	Relation string `json:"relation"`
	Token    string `json:"token,omitempty"`
}

// ReadResponse holds the stored tuples of one set, at the version of the
// token.
type ReadResponse struct {
	Tuples []Tuple `json:"tuples"`
	Token  string  `json:"token"`
}

// ExpandResponse holds the tree of one set.
type ExpandResponse struct {
	Tree  *Tree  `json:"tree"`
	Token string `json:"token"`
}

// readAt picks the version for a read or an expand.
func (s *CheckServer) readAt(ctx context.Context, q ReadRequest) (Snapshot, Subject, error) {
	set := Subject{q.Object, q.Relation}
	if _, err := s.eval.schema.Relation(set.Type, set.Relation); err != nil {
		return Snapshot{}, set, err
	}
	needed, err := s.tokens.Open(q.Token)
	if err != nil {
		return Snapshot{}, set, err
	}
	snap, err := s.snapshot(ctx, needed)
	if err == nil {
		err = s.mustHave(ctx, snap)
	}
	return snap, set, err
}

// Read returns the stored tuples of a set, without following any rule.
func (s *CheckServer) Read(ctx context.Context, q ReadRequest) (ReadResponse, error) {
	snap, set, err := s.readAt(ctx, q)
	if err != nil {
		return ReadResponse{}, err
	}
	res, err := s.Shared.Read(ctx, snap.Version, []Query{{Set: set, Kind: KindAll}})
	if err != nil {
		return ReadResponse{}, err
	}
	out := ReadResponse{Tuples: []Tuple{}, Token: s.tokens.Issue(snap)}
	for _, sub := range res[0].Subjects {
		out.Tuples = append(out.Tuples, Tuple{set.Object, set.Relation, sub})
	}
	return out, nil
}

// Expand returns the tree of a set: who has the relation, and through which
// rule.
func (s *CheckServer) Expand(ctx context.Context, q ReadRequest) (ExpandResponse, error) {
	snap, set, err := s.readAt(ctx, q)
	if err != nil {
		return ExpandResponse{}, err
	}
	tree, err := s.eval.Expand(ctx, snap, set)
	if err != nil {
		return ExpandResponse{}, err
	}
	return ExpandResponse{tree, s.tokens.Issue(snap)}, nil
}

// Handler serves the calls that the gateway forwards.
func (s *CheckServer) Handler(hop *Hop) http.Handler {
	mux := http.NewServeMux()
	check := func(content bool) http.HandlerFunc {
		return hop.handle(s.clock, func(ctx context.Context, c call) (any, error) {
			var q CheckRequest
			if err := decode(c.body, &q); err != nil {
				return nil, err
			}
			ctx = context.WithValue(ctx, callKey{}, c)
			if !content {
				d, err := s.Check(ctx, q)
				return s.response(d, q), err
			}
			d, err := s.ContentCheck(ctx, q)
			out := s.response(d, q)
			if d.Allowed {
				out.Token = s.tokens.Issue(d.snap)
			}
			return out, err
		})
	}
	mux.HandleFunc("POST /v1/check", check(false))
	mux.HandleFunc("POST /v1/content-check", check(true))
	mux.HandleFunc("POST /v1/read", hop.handle(s.clock, func(ctx context.Context, c call) (any, error) {
		var q ReadRequest
		if err := decode(c.body, &q); err != nil {
			return nil, err
		}
		return s.Read(ctx, q)
	}))
	mux.HandleFunc("POST /v1/expand", hop.handle(s.clock, func(ctx context.Context, c call) (any, error) {
		var q ReadRequest
		if err := decode(c.body, &q); err != nil {
			return nil, err
		}
		return s.Expand(ctx, q)
	}))
	return mux
}

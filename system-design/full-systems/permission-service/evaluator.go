// The evaluator: answers one check by following the schema's rules over the
// stored tuples. All of a check, every sub-question and every read, uses the
// one version it was started with. A replica may apply ten commits in the
// meantime; this check does not see them.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"math"
)

// Limits bound the work of one check.
type Limits struct {
	Depth int // nested rules and groups, one inside the other
	Width int // sub-questions and groups in all
	Batch int // groups looked up in one round trip
}

// DefaultLimits are generous for people and tight for loops.
func DefaultLimits() Limits { return Limits{Depth: 25, Width: 10000, Batch: 100} }

// Why is one step of the reason for an answer. The chain leads from the
// question to the stored tuple that decided it.
type Why struct {
	Set  Subject // the question asked at this step
	Rule string  // the part of its rule that decided
	Via  Subject // the object or group the step went through, if any
	Next *Why
}

// Steps writes the chain, one line per step.
func (w *Why) Steps() []string {
	var out []string
	for ; w != nil; w = w.Next {
		line := w.Set.String() + ": " + w.Rule
		if w.Via.Type != "" {
			line += " " + w.Via.String()
		}
		out = append(out, line)
	}
	return out
}

// Work counts what one check needed.
type Work struct {
	Questions int `json:"questions"`  // sub-questions evaluated
	Cached    int `json:"cached"`     // sub-questions answered from the cache
	Reads     int `json:"reads"`      // queries for tuples
	Trips     int `json:"trips"`      // round trips for them
	Index     int `json:"index"`      // group questions the index answered
	Walked    int `json:"walked"`     // groups visited one by one
	IndexMiss int `json:"index_miss"` // times the index was behind
}

// Evaluator answers checks. It is safe for concurrent use.
type Evaluator struct {
	schema *Schema
	reader Backend
	index  *Index       // nil: always walk
	cache  *AnswerCache // nil: keep nothing
	limits Limits
}

// NewEvaluator creates an evaluator. index and cache may be nil.
func NewEvaluator(schema *Schema, reader Backend, index *Index, cache *AnswerCache, limits Limits) *Evaluator {
	return &Evaluator{schema: schema, reader: reader, index: index, cache: cache, limits: limits}
}

// run is one check.
type run struct {
	*Evaluator
	ctx  context.Context
	snap Snapshot
	user Object
	open map[Subject]int // questions being asked right now -> their depth
	got  map[Query]Result
	work *Work
}

// verdict is the answer to a sub-question. A "no" may be provisional: the
// rules led back to a question that is still open further up, and that part
// was counted as no. low is the depth of the outermost such question. A
// provisional no is right for the question at that depth and must not be
// kept as the answer to anything below it.
type verdict struct {
	allowed bool
	low     int
	why     *Why
}

const complete = math.MaxInt

// Check answers q at the version of snap.
func (e *Evaluator) Check(ctx context.Context, snap Snapshot, q Ask) (Answer, Work, error) {
	var work Work
	r := &run{Evaluator: e, ctx: ctx, snap: snap, user: q.User, open: map[Subject]int{}, got: map[Query]Result{}, work: &work}
	v, err := r.ask(q.Set, 0)
	if err != nil {
		return Answer{}, work, err
	}
	return Answer{Allowed: v.allowed, Snap: snap, Why: v.why}, work, nil
}

func (r *run) cached(set Subject) (verdict, bool) {
	if r.cache == nil {
		return verdict{}, false
	}
	a, ok := r.cache.Get(Ask{set, r.user}, r.snap.Version)
	return verdict{a.Allowed, complete, a.Why}, ok
}

func (r *run) keep(set Subject, allowed bool, why *Why) {
	if r.cache != nil {
		r.cache.Put(Ask{set, r.user}, Answer{Allowed: allowed, Snap: r.snap, Why: why})
	}
}

// ask answers whether the user is in set.
func (r *run) ask(set Subject, depth int) (verdict, error) {
	if at, ok := r.open[set]; ok {
		return verdict{low: at}, nil
	}
	if v, ok := r.cached(set); ok {
		r.work.Cached++
		return v, nil
	}
	def, err := r.schema.Relation(set.Type, set.Relation)
	if err != nil {
		return verdict{}, err
	}
	if r.schema.Nestable(set.Type, set.Relation) {
		return r.inGroups([]Subject{set}, depth)
	}
	if depth > r.limits.Depth {
		return verdict{}, fmt.Errorf("%w (%d) at %s", ErrTooDeep, r.limits.Depth, set)
	}
	if r.work.Questions++; r.work.Questions > r.limits.Width {
		return verdict{}, fmt.Errorf("%w (%d) at %s", ErrTooWide, r.limits.Width, set)
	}
	if err := r.prefetch(set); err != nil {
		return verdict{}, err
	}
	r.open[set] = depth
	v, err := r.eval(def, def.Rule, set, depth)
	delete(r.open, set)
	if err != nil {
		return verdict{}, err
	}
	if v.allowed || v.low >= depth {
		// A yes stands on stored tuples only, and a no that depends on nothing
		// further up is final.
		v.low = complete
		r.keep(set, v.allowed, v.why)
	}
	return v, nil
}

func (r *run) eval(def *RelationDef, rule *Rule, set Subject, depth int) (verdict, error) {
	switch rule.Op {
	case OpThis:
		return r.stored(def, set, depth)
	case OpComputed:
		v, err := r.ask(Subject{set.Object, rule.Relation}, depth+1)
		return because(v, set, "everybody with", Subject{set.Object, rule.Relation}), err
	case OpTupleTo:
		return r.follow(rule, set, depth)
	case OpUnion:
		no := verdict{low: complete}
		for _, c := range rule.Children {
			v, err := r.eval(def, c, set, depth)
			if err != nil || v.allowed {
				return v, err
			}
			no.low = min(no.low, v.low)
		}
		return no, nil
	case OpIntersect:
		var v verdict
		var err error
		for _, c := range rule.Children {
			if v, err = r.eval(def, c, set, depth); err != nil || !v.allowed {
				return v, err
			}
		}
		return v, nil
	default: // OpExclude
		base, err := r.eval(def, rule.Children[0], set, depth)
		if err != nil || !base.allowed {
			return base, err
		}
		// The removed side can never lead back to an open question: the schema
		// was refused if it could (see validate). So its no is always final.
		out, err := r.eval(def, rule.Children[1], set, depth)
		if err != nil {
			return verdict{}, err
		}
		if out.allowed {
			return verdict{low: complete, why: &Why{Set: set, Rule: "taken out by " + rule.Children[1].String(), Next: out.why}}, nil
		}
		return base, nil
	}
}

// because puts one more step in front of the reason of a yes.
func because(v verdict, set Subject, rule string, via Subject) verdict {
	if v.allowed {
		v.why = &Why{Set: set, Rule: rule, Via: via, Next: v.why}
	}
	return v
}

// read answers the queries, from the store or from what this check has read
// before. Nothing that a check has read is ever read again at another
// version: the version is fixed for the whole run.
func (r *run) read(qs []Query) ([]Result, error) {
	var missing []Query
	for _, q := range qs {
		if _, ok := r.got[q]; !ok {
			missing = append(missing, q)
		}
	}
	if len(missing) > 0 {
		r.work.Trips++
		r.work.Reads += len(missing)
		res, err := r.reader.Read(r.ctx, r.snap.Version, missing)
		if err != nil {
			return nil, err
		}
		for i, q := range missing {
			r.got[q] = res[i]
		}
	}
	out := make([]Result, len(qs))
	for i, q := range qs {
		out[i] = r.got[q]
	}
	return out, nil
}

// prefetch reads, in one round trip, everything that the rules of set can
// need from the object of set: for a document its viewers, editors, owner,
// banned users and folders. Reading them one after the other as the rules
// come to them would save a few reads and cost a round trip each.
func (r *run) prefetch(set Subject) error {
	var qs []Query
	seen := map[string]bool{}
	var add func(relation string)
	add = func(relation string) {
		at := Subject{set.Object, relation}
		if seen[relation] || r.schema.Nestable(set.Type, relation) {
			return
		}
		seen[relation] = true
		if _, ok := r.cached(at); ok {
			return
		}
		def := r.schema.types[set.Type][relation]
		def.Rule.walk(func(rule *Rule) {
			switch rule.Op {
			case OpThis:
				qs = append(qs, r.storedQueries(def, at)...)
			case OpComputed:
				add(rule.Relation)
			case OpTupleTo:
				qs = append(qs, Query{Set: Subject{set.Object, rule.Tupleset}, Kind: KindAll})
			}
		})
	}
	add(set.Relation)
	_, err := r.read(qs)
	return err
}

// storedQueries are the queries for "this": is the user stored in the set,
// and which usersets are?
func (r *run) storedQueries(def *RelationDef, set Subject) []Query {
	qs := []Query{{Set: set, Kind: KindDirect, User: r.user}}
	if def.acceptsUsersets() {
		qs = append(qs, Query{Set: set, Kind: KindUsersets})
	}
	return qs
}

// stored answers "this": is the user among the stored subjects of set, or in
// one of the usersets stored there?
func (r *run) stored(def *RelationDef, set Subject, depth int) (verdict, error) {
	res, err := r.read(r.storedQueries(def, set))
	if err != nil {
		return verdict{}, err
	}
	if res[0].Found {
		return verdict{true, complete, &Why{Set: set, Rule: "stored for", Via: Subject{Object: r.user}}}, nil
	}
	if len(res) == 1 {
		return verdict{low: complete}, nil
	}
	var groups, others []Subject
	for _, s := range res[1].Subjects {
		if r.schema.Nestable(s.Type, s.Relation) {
			groups = append(groups, s)
		} else {
			others = append(others, s)
		}
	}
	no := verdict{low: complete}
	if len(groups) > 0 {
		v, err := r.inGroups(groups, depth+1)
		if err != nil || v.allowed {
			return because(v, set, "stored for a group:", Subject{}), err
		}
	}
	for _, s := range others {
		v, err := r.ask(s, depth+1)
		if err != nil || v.allowed {
			return because(v, set, "stored for", s), err
		}
		no.low = min(no.low, v.low)
	}
	return no, nil
}

// follow answers a->b: read the objects that a links to and ask b there.
func (r *run) follow(rule *Rule, set Subject, depth int) (verdict, error) {
	res, err := r.read([]Query{{Set: Subject{set.Object, rule.Tupleset}, Kind: KindAll}})
	if err != nil {
		return verdict{}, err
	}
	no := verdict{low: complete}
	for _, link := range res[0].Subjects {
		v, err := r.ask(Subject{link.Object, rule.Relation}, depth+1)
		if err != nil || v.allowed {
			return because(v, set, "through "+rule.Tupleset, Subject{Object: link.Object}), err
		}
		no.low = min(no.low, v.low)
	}
	return no, nil
}

// inGroups answers whether the user is in one of the groups, directly or
// through groups in between: from the index if it has this version, and
// otherwise by a walk. The answer is always complete, because both look at
// everything below the groups.
func (r *run) inGroups(groups []Subject, depth int) (verdict, error) {
	var left []Subject
	for _, g := range groups {
		v, ok := r.cached(g)
		if !ok {
			left = append(left, g)
			continue
		}
		r.work.Cached++
		if v.allowed {
			return v, nil
		}
	}
	if len(left) == 0 {
		return verdict{low: complete}, nil
	}
	if r.index != nil {
		hit, group, via, known := r.index.Contains(r.snap.Version, r.user, left)
		if known {
			r.work.Index++
			if hit {
				why := &Why{Set: group, Rule: "group index, member of", Via: via}
				r.keep(group, true, why)
				return verdict{true, complete, why}, nil
			}
			for _, g := range left {
				r.keep(g, false, nil)
			}
			return verdict{low: complete}, nil
		}
		r.work.IndexMiss++
	}
	return r.walk(left, depth)
}

// visit is a group on the walk's list; from is the position of the group it
// was found in, or -1.
type visit struct {
	group Subject
	from  int
}

// walk goes through the groups level by level, up to Batch groups per round
// trip. A group that turns up twice, for example because two groups contain
// each other, is visited once.
func (r *run) walk(groups []Subject, depth int) (verdict, error) {
	var list []visit
	seen := map[Subject]bool{}
	push := func(g Subject, from int) {
		if !seen[g] {
			seen[g] = true
			list = append(list, visit{g, from})
		}
	}
	for _, g := range groups {
		push(g, -1)
	}
	for start, level := 0, depth; start < len(list); level++ {
		if level > r.limits.Depth {
			return verdict{}, fmt.Errorf("%w (%d) at %s", ErrTooDeep, r.limits.Depth, list[start].group)
		}
		for end := len(list); start < end; {
			batch := list[start:min(start+r.limits.Batch, end)]
			qs := make([]Query, 0, 2*len(batch))
			for _, x := range batch {
				qs = append(qs, Query{Set: x.group, Kind: KindDirect, User: r.user}, Query{Set: x.group, Kind: KindUsersets})
			}
			res, err := r.read(qs)
			if err != nil {
				return verdict{}, err
			}
			r.work.Walked += len(batch)
			for i := range batch {
				if res[2*i].Found {
					return r.found(list, start+i, &Why{Set: list[start+i].group, Rule: "stored for", Via: Subject{Object: r.user}}), nil
				}
				for _, g := range res[2*i+1].Subjects {
					v, ok := r.cached(g)
					if v.allowed {
						return r.found(list, start+i, because(v, list[start+i].group, "contains", g).why), nil
					}
					if !ok {
						push(g, start+i)
					}
				}
			}
			start += len(batch)
			if len(list) > r.limits.Width {
				return verdict{}, fmt.Errorf("%w (%d groups)", ErrTooWide, r.limits.Width)
			}
		}
	}
	for _, x := range list {
		r.keep(x.group, false, nil)
	}
	return verdict{low: complete}, nil
}

// found turns a hit in list[at] into the answer for every group on the way
// back to the start.
func (r *run) found(list []visit, at int, why *Why) verdict {
	r.keep(list[at].group, true, why)
	for from := list[at].from; from >= 0; from = list[at].from {
		why = &Why{Set: list[from].group, Rule: "contains", Via: list[at].group, Next: why}
		at = from
		r.keep(list[at].group, true, why)
	}
	return verdict{true, complete, why}
}

// Tree is an expanded userset: who has the relation, and by which part of
// the rule. Groups are named, not opened.
type Tree struct {
	Set      Subject   `json:"set"`
	Rule     string    `json:"rule"`
	Subjects []Subject `json:"subjects,omitempty"`
	Children []*Tree   `json:"children,omitempty"`
	// Repeated marks a set that is already being expanded further up.
	Repeated bool `json:"repeated,omitempty"`
}

// Expand returns the tree of set at the version of snap.
func (e *Evaluator) Expand(ctx context.Context, snap Snapshot, set Subject) (*Tree, error) {
	r := &run{Evaluator: e, ctx: ctx, snap: snap, open: map[Subject]int{}, got: map[Query]Result{}, work: &Work{}}
	return r.expand(set, 0)
}

func (r *run) expand(set Subject, depth int) (*Tree, error) {
	def, err := r.schema.Relation(set.Type, set.Relation)
	if err != nil {
		return nil, err
	}
	if depth > r.limits.Depth {
		return nil, fmt.Errorf("%w (%d) at %s", ErrTooDeep, r.limits.Depth, set)
	}
	if r.work.Questions++; r.work.Questions > r.limits.Width {
		return nil, fmt.Errorf("%w (%d) at %s", ErrTooWide, r.limits.Width, set)
	}
	if _, ok := r.open[set]; ok {
		return &Tree{Set: set, Rule: def.Rule.String(), Repeated: true}, nil
	}
	r.open[set] = depth
	defer delete(r.open, set)
	return r.expandRule(def.Rule, set, depth)
}

func (r *run) expandRule(rule *Rule, set Subject, depth int) (*Tree, error) {
	t := &Tree{Set: set, Rule: rule.String()}
	add := func(child *Tree, err error) error {
		t.Children = append(t.Children, child)
		return err
	}
	switch rule.Op {
	case OpThis:
		res, err := r.read([]Query{{Set: set, Kind: KindAll}})
		if err != nil {
			return nil, err
		}
		t.Subjects = res[0].Subjects
	case OpComputed:
		if err := add(r.expand(Subject{set.Object, rule.Relation}, depth+1)); err != nil {
			return nil, err
		}
	case OpTupleTo:
		res, err := r.read([]Query{{Set: Subject{set.Object, rule.Tupleset}, Kind: KindAll}})
		if err != nil {
			return nil, err
		}
		for _, link := range res[0].Subjects {
			if err := add(r.expand(Subject{link.Object, rule.Relation}, depth+1)); err != nil {
				return nil, err
			}
		}
	default:
		t.Rule = string(rule.Op)
		for _, c := range rule.Children {
			if err := add(r.expandRule(c, set, depth)); err != nil {
				return nil, err
			}
		}
	}
	return t, nil
}

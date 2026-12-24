// Package oracle answers checks in the simplest way that can be right: it
// replays the commits into plain sets, and follows the rules by recursion.
// No cache, no index, no versions kept side by side, no shared code with the
// evaluator apart from the schema. The tests and the simulation compare the
// service with it.
//
// Author: Animesh Kumar Dubey
package oracle

import (
	ps "tutorials/system-design/full-systems/permission-service"
)

type state map[ps.Subject]map[ps.Subject]bool

// Oracle knows every commit and can answer for any version.
type Oracle struct {
	schema  *ps.Schema
	commits [][]ps.Change // commits[i] made version i+1
	at      ps.Version
	now     state
	memo    map[question]bool
}

type question struct {
	v ps.Version
	q ps.Ask
}

// New returns an oracle at version 0, where nobody may do anything.
func New(schema *ps.Schema) *Oracle {
	return &Oracle{schema: schema, now: state{}, memo: map[question]bool{}}
}

// Sync takes over the commits that the main store has made since the last
// call. Its log holds real changes only (no adding of what is there, no
// removing of what is not), so each commit can also be undone.
func (o *Oracle) Sync(main *ps.Main) error {
	tail, err := main.Follow(o.Head(), 0)
	for _, r := range tail.Records {
		o.commits = append(o.commits, r.Changes)
	}
	return err
}

// Head returns the newest version.
func (o *Oracle) Head() ps.Version { return ps.Version(len(o.commits)) }

// goTo brings the plain sets to version v by doing or undoing commits.
func (o *Oracle) goTo(v ps.Version) {
	for ; o.at < v; o.at++ {
		for _, c := range o.commits[o.at] {
			o.set(c.Tuple, c.Add)
		}
	}
	for ; o.at > v; o.at-- {
		for _, c := range o.commits[o.at-1] {
			o.set(c.Tuple, !c.Add)
		}
	}
}

func (o *Oracle) set(t ps.Tuple, there bool) {
	set := t.Set()
	if !there {
		delete(o.now[set], t.Subject)
		return
	}
	if o.now[set] == nil {
		o.now[set] = map[ps.Subject]bool{}
	}
	o.now[set][t.Subject] = true
}

// Allowed answers q at version v.
func (o *Oracle) Allowed(v ps.Version, q ps.Ask) bool {
	k := question{v, q}
	yes, ok := o.memo[k]
	if !ok {
		o.goTo(v)
		yes = o.member(q.Set, q.User, map[ps.Subject]bool{})
		o.memo[k] = yes
	}
	return yes
}

// EverIn reports whether q is allowed, and whether it is denied, at some
// version from low to high. An answer that matches none of them is wrong by
// any reading of "at least as new as low".
func (o *Oracle) EverIn(low, high ps.Version, q ps.Ask) (allowed, denied bool) {
	for v := low; v <= high; v++ {
		if o.Allowed(v, q) {
			allowed = true
		} else {
			denied = true
		}
	}
	return allowed, denied
}

func (o *Oracle) member(set ps.Subject, user ps.Object, path map[ps.Subject]bool) bool {
	if path[set] {
		return false // asking the same thing again adds nothing
	}
	def, err := o.schema.Relation(set.Type, set.Relation)
	if err != nil {
		return false
	}
	path[set] = true
	defer delete(path, set)
	return o.rule(def.Rule, set, user, path)
}

func (o *Oracle) rule(r *ps.Rule, set ps.Subject, user ps.Object, path map[ps.Subject]bool) bool {
	switch r.Op {
	case ps.OpThis:
		for sub := range o.now[set] {
			if sub == (ps.Subject{Object: user}) || sub.Relation != "" && o.member(sub, user, path) {
				return true
			}
		}
		return false
	case ps.OpComputed:
		return o.member(ps.Subject{Object: set.Object, Relation: r.Relation}, user, path)
	case ps.OpTupleTo:
		for link := range o.now[ps.Subject{Object: set.Object, Relation: r.Tupleset}] {
			if o.member(ps.Subject{Object: link.Object, Relation: r.Relation}, user, path) {
				return true
			}
		}
		return false
	case ps.OpUnion:
		for _, c := range r.Children {
			if o.rule(c, set, user, path) {
				return true
			}
		}
		return false
	case ps.OpIntersect:
		for _, c := range r.Children {
			if !o.rule(c, set, user, path) {
				return false
			}
		}
		return true
	default: // exclusion
		return o.rule(r.Children[0], set, user, path) && !o.rule(r.Children[1], set, user, path)
	}
}

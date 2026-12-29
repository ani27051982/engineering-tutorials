// A sequence CRDT: RGA (Replicated Growable Array, Roh et al. 2011), the
// family Automerge's text type belongs to; Yjs uses YATA, a close relative.
//
// Every character gets a unique, never reused id (Lamport counter, site).
// An insert says "put character c with id X right after the element with
// id O (its origin)". A delete never removes the element; it marks it as a
// tombstone, because a concurrent insert may still name it as its origin.
//
// Integration rule: start right after the origin and skip every element
// whose id is greater than the new one; insert before the first smaller
// one. Ids are Lamport timestamps, so everything inserted after (and
// therefore causally later than) a skipped element is also greater and is
// skipped with it. Two replicas that have integrated the same set of
// operations, in any order that respects "origin first", hold the same
// list: no server, no transform, no ordering point.
//
// Operations are buffered until their dependencies (the origin or the
// deleted element, and the previous operation of the same site) have been
// integrated, so a network that reorders or duplicates messages is fine.
//
// Garbage collection: a tombstone can only be dropped when no future
// operation can ever need it. That needs causal stability, which needs to
// know every replica: see Stable and GC.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strings"
	"unsafe"
)

// ID identifies one character (or one delete) forever.
type ID struct {
	Clock uint64 `json:"c"` // Lamport timestamp
	Site  string `json:"s"`
}

// Less orders ids: by clock, then by site.
func (a ID) Less(b ID) bool {
	if a.Clock != b.Clock {
		return a.Clock < b.Clock
	}
	return a.Site < b.Site
}

// IsZero reports the head sentinel (the virtual element before the text).
func (a ID) IsZero() bool { return a.Clock == 0 && a.Site == "" }

func (a ID) String() string {
	if a.IsZero() {
		return "head"
	}
	return fmt.Sprintf("%d@%s", a.Clock, a.Site)
}

// CRDTOp is an insert ('i') or a delete ('d').
type CRDTOp struct {
	Kind   byte `json:"k"` // 'i' or 'd'
	ID     ID   `json:"id"`
	N      int  `json:"n"`            // per-site sequence number 1, 2, 3...
	Origin ID   `json:"o"`            // insert: the element this goes after
	Ch     rune `json:"ch,omitempty"` // insert: the character
	Target ID   `json:"t"`            // delete: the element to tombstone
}

// MarshalJSON leaves out the field the kind does not use. ("omitempty" does
// nothing for a struct, so without this every insert would also carry an
// empty target and every delete an empty origin.)
func (op CRDTOp) MarshalJSON() ([]byte, error) {
	w := struct {
		Kind   byte `json:"k"`
		ID     ID   `json:"id"`
		N      int  `json:"n"`
		Origin *ID  `json:"o,omitempty"`
		Ch     rune `json:"ch,omitempty"`
		Target *ID  `json:"t,omitempty"`
	}{Kind: op.Kind, ID: op.ID, N: op.N, Ch: op.Ch}
	if op.Kind == 'd' {
		w.Target = &op.Target
	} else {
		w.Origin = &op.Origin
	}
	return json.Marshal(w)
}

type rgaNode struct {
	id, origin ID
	ch         rune
	deleted    bool
	delBy      ID // the delete op, for stability
	delN       int
	insN       int
	prev, next *rgaNode
}

// Replica is one site's copy of an RGA document.
type Replica struct {
	Site  string
	clock uint64
	n     int // ops generated here

	head  *rgaNode // sentinel
	nodes map[ID]*rgaNode
	vv    map[string]int // per site: highest N integrated (contiguous)

	pending []CRDTOp
	visible int
	tombs   int
	known   map[string]map[string]int // replica -> its reported version vector
	members []string

	// IntegrateSteps counts list elements visited while integrating
	// (the CRDT's CPU work, compared with OT's transform calls).
	IntegrateSteps int
	Purged         int
}

// ErrUnknownPosition means an index is outside the visible text.
var ErrUnknownPosition = errors.New("position outside the text")

// NewReplica creates an empty replica. members lists every replica of the
// document (needed only for garbage collection).
func NewReplica(site string, members ...string) *Replica {
	h := &rgaNode{}
	r := &Replica{Site: site, head: h, nodes: map[ID]*rgaNode{{}: h}, vv: map[string]int{},
		known: map[string]map[string]int{}, members: append([]string(nil), members...)}
	sort.Strings(r.members)
	return r
}

// Text returns the visible text.
func (r *Replica) Text() string {
	var sb strings.Builder
	for e := r.head.next; e != nil; e = e.next {
		if !e.deleted {
			sb.WriteRune(e.ch)
		}
	}
	return sb.String()
}

// Len returns the visible length.
func (r *Replica) Len() int { return r.visible }

// Elements returns the number of list elements, tombstones included.
func (r *Replica) Elements() int { return r.visible + r.tombs }

// Tombstones returns the number of deleted elements still kept.
func (r *Replica) Tombstones() int { return r.tombs }

// Pending returns the number of operations waiting for a dependency.
func (r *Replica) Pending() int { return len(r.pending) }

// VV returns a copy of the version vector (per site, highest op integrated).
func (r *Replica) VV() map[string]int {
	out := make(map[string]int, len(r.vv))
	for k, v := range r.vv {
		out[k] = v
	}
	return out
}

func (r *Replica) tick(seen uint64) {
	if seen > r.clock {
		r.clock = seen
	}
}

// nodeAt returns the visible element at index i (0-based).
func (r *Replica) nodeAt(i int) (*rgaNode, error) {
	if i < 0 || i >= r.visible {
		return nil, ErrUnknownPosition
	}
	for e := r.head.next; e != nil; e = e.next {
		if !e.deleted {
			if i == 0 {
				return e, nil
			}
			i--
		}
	}
	return nil, ErrUnknownPosition
}

// IDAt returns the id of the visible character at index i.
func (r *Replica) IDAt(i int) (ID, error) {
	e, err := r.nodeAt(i)
	if err != nil {
		return ID{}, err
	}
	return e.id, nil
}

// IndexOf returns the visible index of the element with id (for a
// tombstone, the index where it would be), and whether it exists.
func (r *Replica) IndexOf(id ID) (int, bool) {
	i := 0
	for e := r.head.next; e != nil; e = e.next {
		if e.id == id {
			return i, true
		}
		if !e.deleted {
			i++
		}
	}
	return i, false
}

// Insert types ch at visible index pos and returns the operation to send.
func (r *Replica) Insert(pos int, ch rune) (CRDTOp, error) {
	origin := ID{}
	if pos > 0 {
		e, err := r.nodeAt(pos - 1)
		if err != nil {
			return CRDTOp{}, err
		}
		origin = e.id
	} else if pos < 0 || pos > r.visible {
		return CRDTOp{}, ErrUnknownPosition
	}
	r.clock++
	r.n++
	op := CRDTOp{Kind: 'i', ID: ID{Clock: r.clock, Site: r.Site}, N: r.n, Origin: origin, Ch: ch}
	r.integrate(op)
	return op, nil
}

// InsertString types s at pos, one operation per character.
func (r *Replica) InsertString(pos int, s string) ([]CRDTOp, error) {
	var ops []CRDTOp
	for _, ch := range s {
		op, err := r.Insert(pos, ch)
		if err != nil {
			return ops, err
		}
		ops = append(ops, op)
		pos++
	}
	return ops, nil
}

// Delete removes the visible character at pos.
func (r *Replica) Delete(pos int) (CRDTOp, error) {
	e, err := r.nodeAt(pos)
	if err != nil {
		return CRDTOp{}, err
	}
	r.clock++
	r.n++
	op := CRDTOp{Kind: 'd', ID: ID{Clock: r.clock, Site: r.Site}, N: r.n, Target: e.id}
	r.integrate(op)
	return op, nil
}

// Receive integrates a remote operation, or buffers it until its
// dependencies are there. Duplicates are ignored. It returns how many
// operations were integrated (this one and any it unblocked).
func (r *Replica) Receive(op CRDTOp) int {
	if r.vv[op.ID.Site] >= op.N {
		return 0 // duplicate
	}
	if !r.ready(op) {
		r.pending = append(r.pending, op)
		return 0
	}
	r.integrate(op)
	count := 1
	for progress := true; progress; {
		progress = false
		for i := 0; i < len(r.pending); i++ {
			p := r.pending[i]
			if r.vv[p.ID.Site] >= p.N {
				r.pending = append(r.pending[:i], r.pending[i+1:]...)
				i--
				continue
			}
			if r.ready(p) {
				r.pending = append(r.pending[:i], r.pending[i+1:]...)
				r.integrate(p)
				count++
				progress = true
				i--
			}
		}
	}
	return count
}

func (r *Replica) ready(op CRDTOp) bool {
	if r.vv[op.ID.Site] != op.N-1 {
		return false // the same site's previous op first
	}
	if op.Kind == 'i' {
		_, ok := r.nodes[op.Origin]
		return ok
	}
	_, ok := r.nodes[op.Target]
	return ok
}

func (r *Replica) integrate(op CRDTOp) {
	r.tick(op.ID.Clock)
	r.vv[op.ID.Site] = op.N
	if op.Kind == 'd' {
		e := r.nodes[op.Target]
		if !e.deleted {
			e.deleted, e.delBy, e.delN = true, op.ID, op.N
			r.visible--
			r.tombs++
		}
		return
	}
	left := r.nodes[op.Origin]
	for left.next != nil && op.ID.Less(left.next.id) {
		left = left.next
		r.IntegrateSteps++
	}
	r.IntegrateSteps++
	e := &rgaNode{id: op.ID, origin: op.Origin, ch: op.Ch, insN: op.N, prev: left, next: left.next}
	if left.next != nil {
		left.next.prev = e
	}
	left.next = e
	r.nodes[op.ID] = e
	r.visible++
}

// ObserveVV records a version vector another replica reported (piggybacked
// on its messages or sent periodically). Our own is always current.
func (r *Replica) ObserveVV(site string, vv map[string]int) {
	cur, ok := r.known[site]
	if !ok {
		cur = map[string]int{}
		r.known[site] = cur
	}
	for k, v := range vv {
		if v > cur[k] {
			cur[k] = v
		}
	}
}

// Stable reports whether operation N of site is causally stable here:
// every member has reported having integrated it. Its second condition
// closes the reordering hole: we must also have integrated everything each
// member had made by the time of its report, otherwise an operation that
// member created before seeing the delete (and that may name the tombstone
// as its origin) could still be on its way to us.
func (r *Replica) Stable(site string, n int) bool {
	if len(r.members) == 0 {
		return false
	}
	for _, m := range r.members {
		var vv map[string]int
		if m == r.Site {
			vv = r.vv
		} else {
			vv = r.known[m]
		}
		if vv[site] < n || r.vv[m] < vv[m] {
			return false
		}
	}
	return true
}

// GCMode selects the tombstone collection rule.
type GCMode string

const (
	// GCSafe drops a tombstone only when its delete is stable, the
	// tombstone's own insert and every insert that names it as origin are
	// stable, and no buffered op refers to it.
	GCSafe GCMode = "safe"
	// GCNaive drops a tombstone as soon as every replica has reported its
	// delete, ignoring in-flight inserts and unstable children: replicas
	// can diverge or get stuck (see the regression tests).
	GCNaive GCMode = "naive"
)

// GC removes collectable tombstones and returns how many it removed.
func (r *Replica) GC(mode GCMode) int {
	unstableOrigins := map[ID]bool{}
	if mode == GCSafe {
		for e := r.head.next; e != nil; e = e.next {
			if !r.Stable(e.id.Site, e.insN) {
				unstableOrigins[e.origin] = true
			}
		}
		for _, p := range r.pending {
			unstableOrigins[p.Origin] = true
			unstableOrigins[p.Target] = true
		}
	}
	removed := 0
	for e := r.head.next; e != nil; {
		next := e.next
		if e.deleted && r.collectable(e, mode, unstableOrigins) {
			e.prev.next = e.next
			if e.next != nil {
				e.next.prev = e.prev
			}
			delete(r.nodes, e.id)
			r.tombs--
			removed++
		}
		e = next
	}
	r.Purged += removed
	return removed
}

func (r *Replica) collectable(e *rgaNode, mode GCMode, unstableOrigins map[ID]bool) bool {
	if mode == GCNaive {
		for _, m := range r.members {
			vv := r.known[m]
			if m == r.Site {
				vv = r.vv
			}
			if vv[e.delBy.Site] < e.delN {
				return false
			}
		}
		return true
	}
	return r.Stable(e.delBy.Site, e.delN) && r.Stable(e.id.Site, e.insN) && !unstableOrigins[e.id]
}

// MemberVV is a version vector report (for scenario output).
type MemberVV struct {
	Site string         `json:"site"`
	VV   map[string]int `json:"vv"`
}

// Footprint is the size of the replica's metadata.
type Footprint struct {
	Visible    int `json:"visible_chars"`
	Tombstones int `json:"tombstones"`
	// NaiveBytes encodes every element on its own: id, origin, character,
	// deleted flag (varints, site as an index into a site table).
	NaiveBytes int `json:"naive_bytes"`
	// RunBytes merges runs (same site, consecutive clocks, each the origin
	// of the next, same deleted flag) into one item, the trick that makes
	// Yjs and Automerge documents small; deleted runs keep no characters.
	RunBytes int `json:"run_bytes"`
	Runs     int `json:"runs"`
	// TextBytes is the UTF-8 size of the visible text (what OT stores).
	TextBytes int `json:"text_bytes"`
}

func uvarintLen(x uint64) int {
	n := 1
	for x >= 0x80 {
		x >>= 7
		n++
	}
	return n
}

// Footprint measures the replica.
func (r *Replica) Footprint() Footprint {
	sites := map[string]int{}
	siteIdx := func(s string) int {
		if i, ok := sites[s]; ok {
			return i
		}
		sites[s] = len(sites)
		return sites[s]
	}
	f := Footprint{Visible: r.visible, Tombstones: r.tombs, TextBytes: len(r.Text())}
	for e := r.head.next; e != nil; e = e.next {
		f.NaiveBytes += uvarintLen(e.id.Clock) + uvarintLen(uint64(siteIdx(e.id.Site))) +
			uvarintLen(e.origin.Clock) + uvarintLen(uint64(siteIdx(e.origin.Site))) + 1 + len(string(e.ch))
	}
	for e := r.head.next; e != nil; {
		start := e
		length := 1
		for e.next != nil && e.next.id.Site == e.id.Site && e.next.id.Clock == e.id.Clock+1 &&
			e.next.origin == e.id && e.next.deleted == e.deleted {
			e = e.next
			length++
		}
		f.Runs++
		f.RunBytes += uvarintLen(start.id.Clock) + uvarintLen(uint64(siteIdx(start.id.Site))) +
			uvarintLen(start.origin.Clock) + uvarintLen(uint64(siteIdx(start.origin.Site))) + uvarintLen(uint64(length)) + 1
		if !start.deleted {
			for x := start; ; x = x.next {
				f.RunBytes += len(string(x.ch))
				if x == e {
					break
				}
			}
		}
		e = e.next
	}
	for s := range sites {
		f.NaiveBytes += len(s) + 1
		f.RunBytes += len(s) + 1
	}
	return f
}

// NodeBytes is the in-memory size of one list element (the struct only;
// the id map adds roughly as much again).
func NodeBytes() int { return int(unsafe.Sizeof(rgaNode{})) }

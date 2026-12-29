// A seeded random search for lost and doubled edits. Several people edit one
// document while everything around them fails: answers get lost, requests
// arrive twice or much later, people go offline and come back after the
// history was compacted, pages are reloaded, servers crash and restart, the
// document moves, the log refuses writes. Whatever the order, at the end
//
//   - every client shows exactly the server's text,
//   - every acknowledged operation is in the log exactly once, at the
//     revision that was answered,
//   - every character typed in a session that is still open is in the log
//     exactly once, acknowledged or not (a session that wrongly kept the
//     client id of the one before it is told so and starts again),
//   - a comment still stands in front of the character it was made on.
//
// A failing seed replays the same run.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"math/rand"
	"slices"
	"testing"
	"time"
)

// Every typed character is unique (a private-use code point), so the log
// shows whether it was applied zero, one or two times.
const firstToken = 0xF0000

type faultMode struct {
	// undoAndRestore adds undo, redo and restores. They put old text back on
	// purpose, so the characters are no longer unique.
	undoAndRestore bool
}

type session struct {
	cl      *Client
	offline bool
	typed   []rune // characters this session inserted
	rebases int
	keptID  bool // reloaded, and still uses the client id from before
}

type post struct {
	from    *session
	out     Outgoing
	user    string
	rebases int // of the session, when it was sent
}

type opID struct {
	user, client string
	seq          int
}

type faultRun struct {
	t        *testing.T
	seed     int64
	rng      *rand.Rand
	mode     faultMode
	c        *Cluster
	clock    *ManualClock
	users    []string
	open     []*session
	net      []post // sent, not delivered (or to be delivered again)
	log      []Entry
	acked    map[opID]int
	nextID   int
	next     rune
	anchors  map[int]rune // comment id -> the character it stands before
	deleted  map[rune]bool
	recovers int // rebases after 410
	halfDone int // of these, with the operation in flight already committed
	dups     int // recognised resends
}

func (f *faultRun) fatalf(format string, args ...any) {
	f.t.Helper()
	f.t.Fatalf("seed %d: %s", f.seed, fmt.Sprintf(format, args...))
}

func (f *faultRun) owner() *Node {
	n, err := f.c.Owner("doc")
	if err != nil {
		return nil // failing over
	}
	return n
}

// submit delivers one POST and copies what it added to the log.
func (f *faultRun) submit(p post) (rev int, err error) {
	n := f.owner()
	if n == nil {
		return 0, ErrNodeDown
	}
	e, dup, err := n.Submit("doc", p.user, p.out.Client, p.out.Seq, p.out.BaseRev, p.out.Op)
	f.follow()
	if err != nil {
		if errors.Is(err, ErrFuture) || errors.Is(err, ErrBadOp) || errors.Is(err, ErrForbidden) {
			f.fatalf("submit %+v: %v", p.out, err)
		}
		return 0, err
	}
	if dup {
		f.dups++
	}
	return e.Rev, nil
}

func (f *faultRun) follow() {
	es, err := f.c.Store.ReadFrom("doc", len(f.log))
	if err != nil {
		f.fatalf("the test lost track of the log: %v", err)
	}
	f.log = append(f.log, es...)
}

// answered is the client getting a 200.
func (f *faultRun) answered(p post, rev int) {
	f.acked[opID{p.user, p.out.Client, p.out.Seq}] = rev
	if p.out.Client == p.from.cl.ID {
		p.from.cl.Committed(p.out.Seq, rev)
	}
}

func (f *faultRun) newSession(user, id string) *session {
	kept := id != ""
	for try := 0; ; try++ {
		if try == 20 { // 10 s without an owner: every server is down
			f.restartAll()
		}
		if try == 60 {
			_, err := f.c.Owner("doc")
			f.fatalf("no server can open the document: %v", err)
		}
		if n := f.owner(); n != nil {
			if rev, text, err := n.Read("doc"); err == nil {
				if id == "" {
					f.nextID++
					id = fmt.Sprintf("tab-%d", f.nextID)
				}
				cl := NewClient(id, rev, text)
				cl.User, cl.UndoLimit = user, 5
				return &session{cl: cl, keptID: kept}
			}
		}
		f.clock.Advance(500 * time.Millisecond)
	}
}

func (f *faultRun) send(s *session, out *Outgoing) {
	if out != nil && !s.offline {
		f.net = append(f.net, post{from: s, out: *out, user: s.cl.User, rebases: s.rebases})
	}
}

func (f *faultRun) edit(s *session) {
	n := len(s.cl.Text)
	var out *Outgoing
	var err error
	switch k := f.rng.Intn(10); {
	case f.mode.undoAndRestore && k == 0:
		out, err = s.cl.Undo()
	case f.mode.undoAndRestore && k == 1:
		out, err = s.cl.Redo()
	case k <= 3 && n > 0:
		pos := f.rng.Intn(n)
		count := 1 + f.rng.Intn(min(3, n-pos))
		for _, r := range s.cl.Text[pos : pos+count] {
			f.deleted[r] = true
		}
		out, err = s.cl.Local(DeleteAt(n, pos, count))
	default:
		text := ""
		for i := f.rng.Intn(3); i >= 0; i-- {
			f.next++
			text += string(f.next)
			s.typed = append(s.typed, f.next)
		}
		out, err = s.cl.Local(InsertAt(n, f.rng.Intn(n+1), text))
	}
	if err != nil {
		f.fatalf("%s edits: %v", s.cl.ID, err)
	}
	f.send(s, out)
}

// read is one poll of the stream, with the way back after a 410: resend the
// operation in flight, then rebase on the current text.
func (f *faultRun) read(s *session, most int) {
	n := f.owner()
	if n == nil {
		return
	}
	es, _, _, err := n.Since("doc", s.cl.Rev)
	if errors.Is(err, ErrTooOld) {
		if p := s.cl.Pending(); p != nil {
			at := post{from: s, out: *p, user: s.cl.User}
			switch rev, err := f.submit(at); {
			case err == nil && f.rng.Intn(3) == 0:
				return // this answer is lost too: the next read tries again
			case err == nil:
				f.answered(at, rev)
			case !errors.Is(err, ErrTooOld):
				return
			}
		}
		if n = f.owner(); n == nil {
			return
		}
		rev, text, err := n.Read("doc")
		if err != nil {
			return
		}
		if s.cl.committed > 0 {
			f.halfDone++
		}
		out, err := s.cl.Rebase(rev, text)
		if err != nil {
			f.fatalf("%s rebase: %v", s.cl.ID, err)
		}
		f.recovers++
		s.rebases++
		f.send(s, out)
		return
	}
	if err != nil {
		if errors.Is(err, ErrFuture) {
			f.fatalf("%s at %d: %v", s.cl.ID, s.cl.Rev, err)
		}
		return
	}
	for _, e := range es[:min(most, len(es))] {
		out, err := s.cl.ReceiveEntry(e)
		if errors.Is(err, ErrSeqReused) && s.keptID {
			f.renew(s)
			return
		}
		if err != nil {
			f.fatalf("%s receives %d: %v", s.cl.ID, e.Rev, err)
		}
		f.send(s, out)
	}
}

func (f *faultRun) deliver() {
	if len(f.net) == 0 {
		return
	}
	i := f.rng.Intn(len(f.net)) // any order
	p := f.net[i]
	if f.rng.Intn(4) > 0 { // else it arrives a second time later
		f.net = slices.Delete(f.net, i, i+1)
	}
	rev, err := f.submit(p)
	if err == nil && !p.from.offline && f.rng.Intn(3) > 0 { // else the answer is lost
		f.answered(p, rev)
	}
	if errors.Is(err, ErrSeqReused) {
		if now := p.from.cl.Pending(); slices.Contains(f.open, p.from) && !p.from.keptID && now != nil && now.Seq == p.out.Seq && p.rebases == p.from.rebases {
			f.fatalf("%s never reused an id, but its operation %d was refused: %v", p.from.cl.ID, p.out.Seq, err)
		}
		if p.from.keptID { // else a late copy of a request the client has given up
			f.renew(p.from)
		}
	}
}

// renew is what a page does when it is told that its client id was used
// before (never silently): it starts a new session with a new id.
func (f *faultRun) renew(s *session) {
	if at := slices.Index(f.open, s); at >= 0 {
		f.open[at] = f.newSession(s.cl.User, "")
	}
}

func (f *faultRun) step() {
	s := f.open[f.rng.Intn(len(f.open))]
	nodes := f.c.Nodes()
	node := nodes[f.rng.Intn(len(nodes))]
	switch k := f.rng.Intn(100); {
	case k < 30:
		f.edit(s)
	case k < 55:
		f.deliver()
	case k < 80:
		if !s.offline {
			f.read(s, 1+f.rng.Intn(5))
		}
	case k < 85: // no answer for a while: send the same operation again
		if !s.offline {
			f.send(s, s.cl.Pending())
		}
	case k < 88:
		// Offline for long enough that the others outrun the kept history.
		s.offline = !s.offline || f.rng.Intn(3) > 0
	case k < 90: // reload; half of the time the page keeps its client id
		id := ""
		if f.rng.Intn(2) == 0 {
			id = s.cl.ID
		}
		f.open[slices.Index(f.open, s)] = f.newSession(s.cl.User, id)
	case k < 91:
		if _, err := f.c.Crash(node.ID); err != nil {
			f.fatalf("%v", err)
		}
	case k < 93:
		if err := f.c.Restart(node.ID); err != nil {
			f.fatalf("%v", err)
		}
	case k < 94:
		_ = f.c.Move("doc", node.ID) // may be refused
	case k < 95:
		f.c.Store.FailNextAppends(1 + f.rng.Intn(2))
	case k < 96:
		if n := f.owner(); n != nil {
			if f.mode.undoAndRestore {
				_, _ = n.Restore("doc", s.cl.User, f.rng.Intn(len(f.log)+1)) // 410 for most old ones
				f.follow()
			} else if rev, text, err := n.Read("doc"); err == nil && len(text) > 0 {
				r := []rune(text)
				pos := f.rng.Intn(len(r))
				if cm, err := n.AddComment("doc", s.cl.User, rev, pos, "?"); err == nil {
					f.anchors[cm.ID] = r[pos]
				}
			}
		}
	default:
		f.clock.Advance(time.Duration(f.rng.Intn(1500)) * time.Millisecond)
		f.c.Tick()
	}
}

func (f *faultRun) restartAll() {
	for _, n := range f.c.Nodes() {
		if err := f.c.Restart(n.ID); err != nil {
			f.fatalf("%v", err)
		}
	}
}

func (f *faultRun) finish() {
	f.c.Store.FailNextAppends(0)
	f.restartAll()
	f.clock.Advance(5 * time.Second)
	for len(f.net) > 0 { // everything still on its way arrives
		f.deliver()
	}
	for round := 0; ; round++ {
		if round > 2000 {
			f.fatalf("the clients never came to rest")
		}
		busy := len(f.net) > 0
		f.deliver()
		for _, s := range f.open {
			s.offline = false
			f.send(s, s.cl.Pending())
			f.read(s, 1000)
			busy = busy || s.cl.State() != Synchronized || s.cl.Rev != len(f.log)
		}
		if !busy {
			return
		}
	}
}

func (f *faultRun) check() {
	_, text, err := f.owner().Read("doc")
	if err != nil {
		f.fatalf("%v", err)
	}
	for _, s := range f.open {
		if string(s.cl.Text) != text {
			f.fatalf("%s shows %q, the server %q", s.cl.ID, string(s.cl.Text), text)
		}
	}
	replay := []rune{}
	inserted := map[rune]int{}
	at := map[opID]int{}
	for i, e := range f.log {
		if e.Rev != i+1 {
			f.fatalf("log entry %d is revision %d", i, e.Rev)
		}
		if replay, err = ApplyRunes(replay, e.Op); err != nil {
			f.fatalf("replay of %d: %v", e.Rev, err)
		}
		for _, c := range e.Op {
			for _, r := range c.Insert {
				inserted[r]++
			}
		}
		if id := (opID{e.User, e.Client, e.Seq}); e.Client != "" {
			if at[id] != 0 {
				f.fatalf("%+v was applied twice, as %d and %d", id, at[id], e.Rev)
			}
			at[id] = e.Rev
		}
	}
	if string(replay) != text {
		f.fatalf("the log gives %q, the server has %q", string(replay), text)
	}
	for id, rev := range f.acked {
		if at[id] != rev {
			f.fatalf("%+v was acknowledged as revision %d, the log has it at %d", id, rev, at[id])
		}
	}
	if f.mode.undoAndRestore {
		return
	}
	for r, n := range inserted {
		if n > 1 {
			f.fatalf("character %d was inserted %d times", r-firstToken, n)
		}
	}
	for _, s := range f.open {
		if s.keptID {
			// The one case the server cannot tell from a resend: the same id
			// and number as another session's edit that is no longer in the
			// kept log. This is why the guide asks for a new id per session.
			continue
		}
		for _, r := range s.typed {
			// A character may be typed and deleted again before it is sent.
			if inserted[r] == 0 && !f.deleted[r] {
				f.fatalf("%s typed character %d and it was lost", s.cl.ID, r-firstToken)
			}
		}
	}
	comments, _ := f.owner().Comments("doc")
	runes := []rune(text)
	for _, cm := range comments {
		if want := f.anchors[cm.ID]; !f.deleted[want] && (cm.Pos >= len(runes) || runes[cm.Pos] != want) {
			f.fatalf("comment %d is no longer in front of character %d", cm.ID, want-firstToken)
		}
	}
}

func runWithFaults(t *testing.T, seed int64, steps int, mode faultMode) *faultRun {
	rng := rand.New(rand.NewSource(seed))
	clock := NewManualClock(Epoch)
	f := &faultRun{t: t, seed: seed, rng: rng, mode: mode, clock: clock, users: []string{"alice", "bob", "carol"},
		acked: map[opID]int{}, next: firstToken, anchors: map[int]rune{}, deleted: map[rune]bool{},
		c: NewCluster(ClusterConfig{Nodes: 3, Clock: clock, SnapshotEvery: 2 + rng.Intn(8), KeepLog: 1 + rng.Intn(12), RoleCacheTTL: 5 * time.Second})}
	if err := f.c.Create("doc", "alice", ""); err != nil {
		t.Fatal(err)
	}
	for _, u := range f.users[1:] {
		if err := f.c.Store.SetRole("doc", u, RoleEditor); err != nil {
			t.Fatal(err)
		}
	}
	for i := 0; i < 2+rng.Intn(3); i++ {
		f.open = append(f.open, f.newSession(f.users[i%3], ""))
	}
	for i := 0; i < steps; i++ {
		f.step()
	}
	f.finish()
	f.check()
	return f
}

func TestNoAcknowledgedEditIsLostOrDoubledUnderFaults(t *testing.T) {
	recovers, halfDone, dups := 0, 0, 0
	for seed := int64(1); seed <= 150; seed++ {
		f := runWithFaults(t, seed, 400, faultMode{undoAndRestore: seed%3 == 0})
		recovers += f.recovers
		halfDone += f.halfDone
		dups += f.dups
	}
	if recovers < 100 || halfDone < 10 || dups < 100 {
		t.Errorf("only %d recoveries after 410 (%d with the operation in flight committed) and %d resends: the search no longer reaches the hard cases", recovers, halfDone, dups)
	}
}

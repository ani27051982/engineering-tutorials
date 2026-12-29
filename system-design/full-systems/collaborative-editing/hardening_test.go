// Unit tests for the parts that keep one bad request, one lost answer or
// one paused server from hurting anybody else: limits on operations, the
// client's way back after a lost answer, presence bounds, fencing of
// comments, the role cache, and the HTTP server's own safety nets.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestApplyRefusesLengthsThatWrapAround(t *testing.T) {
	doc := []rune("Hello, world")
	for _, op := range []Op{
		{{Retain: math.MaxInt}, {Delete: math.MaxInt}, {Retain: 14}}, // adds up to 12
		{{Delete: math.MaxInt}, {Delete: math.MaxInt}, {Delete: 14}},
		{{Retain: -1}, {Retain: 13}},
		{{Retain: 11}}, {{Retain: 13}},
	} {
		if out, err := ApplyRunes(doc, op); !errors.Is(err, ErrBadOp) {
			t.Errorf("%v = %q, %v, want ErrBadOp", op, string(out), err)
		}
	}
	d := NewDocument("d", 0, string(doc))
	logged := 0
	persist := func(Entry) error { logged++; return nil }
	if _, _, err := d.Submit("a", "u", 1, 0, Op{{Retain: math.MaxInt}, {Delete: math.MaxInt}, {Retain: 14}}, Epoch, persist); !errors.Is(err, ErrBadOp) || logged != 0 {
		t.Errorf("submit: %v, %d entries logged, want a refusal before the log", err, logged)
	}
}

func TestOperationLimits(t *testing.T) {
	list := func(piece string, n int) []byte {
		return []byte("[" + strings.TrimSuffix(strings.Repeat(piece+",", n), ",") + "]")
	}
	var op submittedOp
	if err := json.Unmarshal(list(`"a"`, MaxOpComponents), &op); err != nil || len(op) != 1 || len(op[0].Insert) != MaxOpComponents {
		t.Errorf("as many components as allowed: %v, %d left", err, len(op))
	}
	for name, data := range map[string][]byte{
		"components":     list(`"a"`, MaxOpComponents+1),
		"one length":     []byte(fmt.Sprintf("[%d]", MaxDocLen+1)),
		"sum of lengths": []byte(fmt.Sprintf(`[%d,"x",-1]`, MaxDocLen)),
	} {
		if err := json.Unmarshal(data, &op); !errors.Is(err, ErrBadOp) {
			t.Errorf("over the limit of %s: %v, want ErrBadOp", name, err)
		}
	}
	d := NewDocument("d", 0, strings.Repeat("x", MaxDocLen))
	if _, _, err := d.Submit("a", "u", 1, 0, InsertAt(MaxDocLen, 0, "y"), Epoch, nil); !errors.Is(err, ErrBadOp) {
		t.Errorf("a document past MaxDocLen: %v, want ErrBadOp", err)
	}
	if _, _, err := d.Submit("a", "u", 1, 0, DeleteAt(MaxDocLen, 0, 1), Epoch, nil); err != nil {
		t.Errorf("a full document must still shrink: %v", err)
	}
}

// Transforming splits operations. An entry of the stream may therefore have
// more components than anybody may send, and clients must still read it.
func TestASplitOperationCanStillBeRead(t *testing.T) {
	const n, pairs = 12000, 4000
	d := NewDocument("d", 0, strings.Repeat("x", n))
	for i := range 3 {
		var op Op
		op.Retain(i * pairs)
		for range pairs {
			op.Insert("y").Retain(1)
		}
		op.Retain(n - (i+1)*pairs)
		if _, _, err := d.Submit(fmt.Sprint("c", i), "u", 1, 0, op, Epoch, nil); err != nil {
			t.Fatal(err)
		}
	}
	e, _, err := d.Submit("last", "u", 1, 0, DeleteAt(n, 0, n), Epoch, nil)
	if err != nil || len(e.Op) <= MaxOpComponents {
		t.Fatalf("%v, %d components: the test needs a longer operation", err, len(e.Op))
	}
	data, _ := json.Marshal(e)
	var back Entry
	if err := json.Unmarshal(data, &back); err != nil || !slices.Equal(back.Op, e.Op) {
		t.Errorf("reading an entry of %d components: %v", len(e.Op), err)
	}
}

// The builder inside Transform, Compose and UnmarshalJSON must give exactly
// what Op's own methods give.
func TestBuilderKeepsTheCanonicalForm(t *testing.T) {
	rng := rand.New(rand.NewSource(1))
	for i := 0; i < 2000; i++ {
		var want Op
		var b opBuilder
		for k := rng.Intn(12); k >= 0; k-- {
			switch n := rng.Intn(3); rng.Intn(3) {
			case 0:
				want.Retain(n)
				b.Retain(n)
			case 1:
				want.Delete(n)
				b.Delete(n)
			default:
				want.Insert("abc"[:n])
				b.Insert("abc"[:n])
			}
		}
		if got := b.Op(); got.String() != want.String() {
			t.Fatalf("%v, want %v", got, want)
		}
	}
}

func TestServerPutsTheLaterInsertInFront(t *testing.T) {
	d := NewDocument("d", 0, "abc")
	for _, s := range []string{"X", "Y"} {
		if _, _, err := d.Submit(s, "u", 1, 0, InsertAt(3, 1, s), Epoch, nil); err != nil {
			t.Fatal(err)
		}
	}
	if d.Text() != "aYXbc" {
		t.Fatalf("X was ordered first, Y second: %q, want aYXbc", d.Text())
	}
}

func TestResendsAreRecognisedPerOperation(t *testing.T) {
	d := NewDocument("d", 0, "")
	submit := func(seq, base int, op Op) (Entry, bool, error) { return d.Submit("c", "u", seq, base, op, Epoch, nil) }
	for i, s := range []string{"1", "2", "3"} {
		if _, _, err := submit(i+1, i, InsertAt(i, i, s)); err != nil {
			t.Fatal(err)
		}
	}
	if e, dup, err := submit(1, 0, InsertAt(0, 0, "1")); err != nil || !dup || e.Rev != 1 {
		t.Errorf("an older operation: %+v %v %v, want its own revision 1", e, dup, err)
	}
	if _, _, err := submit(2, 1, Op{{Retain: 7}}); !errors.Is(err, ErrSeqReused) {
		t.Errorf("a used number: %v, want ErrSeqReused", err)
	}
	if _, _, err := submit(2, 0, Op{{Retain: 7}}); !errors.Is(err, ErrSeqReused) {
		t.Errorf("a used number with an operation that does not even fit: %v, want ErrSeqReused", err)
	}
	// With the history gone only the latest operation can be a resend.
	d.TrimHistory(3)
	if e, dup, err := submit(3, 2, InsertAt(2, 2, "3")); err != nil || !dup || e.Rev != 3 {
		t.Errorf("the latest operation without its history: %+v %v %v", e, dup, err)
	}
	if _, _, err := submit(1, 0, InsertAt(0, 0, "1")); !errors.Is(err, ErrSeqReused) {
		t.Errorf("an older one without its history: %v, want ErrSeqReused", err)
	}
	if d.Text() != "123" {
		t.Errorf("text %q", d.Text())
	}
}

// Bug: the operation in flight was logged but its answer got lost. After a
// long time offline the client resent it (answered "duplicate"), found the
// stream compacted (410), rebased all its work under the same sequence
// number, and the server dropped it as a duplicate: everything typed offline
// was gone, with a 200.
func TestRebaseAfterALostAnswerKeepsOfflineWork(t *testing.T) {
	for _, offline := range []string{"", "OFFLINE "} {
		c, _ := newTestCluster(t, ClusterConfig{Nodes: 1, SnapshotEvery: 10, KeepLog: 5})
		n, _ := c.Owner("doc")
		cl := NewClient("a", 0, "hello")
		cl.User = "alice"
		o, _ := cl.Local(InsertAt(5, 5, "FIRST "))
		if _, _, err := n.Submit("doc", "alice", o.Client, o.Seq, o.BaseRev, o.Op); err != nil {
			t.Fatal(err)
		} // ... and the answer is lost
		if offline != "" {
			if o, _ := cl.Local(InsertAt(11, 11, offline)); o != nil {
				t.Fatal("not buffered")
			}
		}
		for i := 1; i <= 40; i++ {
			rev, text, _ := n.Read("doc")
			if _, _, err := n.Submit("doc", "alice", "b", i, rev, InsertAt(len(text), 0, "b")); err != nil {
				t.Fatal(err)
			}
		}
		p := cl.Pending()
		e, dup, err := n.Submit("doc", "alice", p.Client, p.Seq, p.BaseRev, p.Op)
		if err != nil || !dup || e.Rev != 1 {
			t.Fatalf("resend: %+v %v %v", e, dup, err)
		}
		cl.Committed(p.Seq, e.Rev)
		if _, _, _, err := n.Since("doc", cl.Rev); !errors.Is(err, ErrTooOld) {
			t.Fatalf("stream: %v, want too old", err)
		}
		rev, text, _ := n.Read("doc")
		out, err := cl.Rebase(rev, text)
		if err != nil || (out == nil) != (offline == "") {
			t.Fatalf("rebase: %+v %v", out, err)
		}
		if out != nil {
			if out.Seq != 2 {
				t.Errorf("seq %d, want a new one", out.Seq)
			}
			e, dup, err := n.Submit("doc", "alice", out.Client, out.Seq, out.BaseRev, out.Op)
			if err != nil || dup {
				t.Fatalf("submit after the rebase: %+v %v %v", e, dup, err)
			}
			es, _, _, _ := n.Since("doc", cl.Rev)
			if _, err := cl.ReceiveEntry(es[0]); err != nil {
				t.Fatal(err)
			}
		}
		want := strings.Repeat("b", 40) + "helloFIRST " + offline
		if _, text, _ = n.Read("doc"); text != want || string(cl.Text) != want || cl.State() != Synchronized {
			t.Errorf("server %q, client %q (%s), want %q", text, string(cl.Text), cl.State(), want)
		}
	}
}

func TestClientKnowsItsOwnOperationsByUserToo(t *testing.T) {
	cl := NewClient("tab", 0, "abc")
	cl.User = "alice"
	if _, err := cl.Local(InsertAt(3, 3, "A")); err != nil {
		t.Fatal(err)
	}
	// Bob's client has the same id and the same sequence number.
	if _, err := cl.ReceiveEntry(Entry{Rev: 1, Client: "tab", User: "bob", Seq: 1, Op: InsertAt(3, 0, "B")}); err != nil {
		t.Fatal(err)
	}
	if string(cl.Text) != "BabcA" || cl.State() != AwaitingConfirm {
		t.Fatalf("after bob's edit: %q, %s", string(cl.Text), cl.State())
	}
	if _, err := cl.ReceiveEntry(Entry{Rev: 2, Client: "tab", User: "alice", Seq: 1, Op: InsertAt(4, 4, "A")}); err != nil || cl.State() != Synchronized {
		t.Fatalf("after her own: %v, %s", err, cl.State())
	}
}

// Bug: a page was reloaded and kept its client id. The edit it had sent
// before arrived late, came back in the stream as (same id, seq 1), and the
// new session took it for its own first edit: from then on its text was not
// the server's.
func TestAReloadedPageDoesNotTakeTheOldPagesEditForItsOwn(t *testing.T) {
	d := NewDocument("doc", 0, "abc")
	old := NewClient("tab", 0, "abc")
	late, _ := old.Local(InsertAt(3, 0, "OLD "))
	page := NewClient("tab", 0, "abc") // reloaded with the same id
	if _, err := page.Local(InsertAt(3, 3, " NEW")); err != nil {
		t.Fatal(err)
	}
	e, _, err := d.Submit(late.Client, "", late.Seq, late.BaseRev, late.Op, Epoch, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := page.ReceiveEntry(e); !errors.Is(err, ErrSeqReused) {
		t.Fatalf("the page took %s for its own edit (error %v)", e.Op, err)
	}
	if string(page.Text) != "abc NEW" || page.Rev != 0 {
		t.Fatalf("refusing changed the page: %q at %d", string(page.Text), page.Rev)
	}
}

func TestPresenceIsBounded(t *testing.T) {
	p := NewPresence(100 * time.Millisecond)
	at := Epoch
	for i := 0; i < 1000; i++ {
		at = at.Add(time.Millisecond)
		p.Update(fmt.Sprintf("tab-%04d", i), "dave", i, at)
	}
	p.Update("tab-0999", "erin", 7, at) // dave's client id does not touch dave's cursor
	all := p.All()
	if len(all) != MaxCursorsPerUser+1 || all[0].Client != "tab-0990" || all[9].User != "dave" || all[9].Pos != 999 || all[10].User != "erin" {
		t.Fatalf("%d cursors: %+v", len(all), all)
	}
	p.Expire(at.Add(CursorTTL - time.Millisecond))
	if n := len(p.All()); n != 2 {
		t.Errorf("%d cursors, want the 2 refreshed last", n)
	}
	p.Expire(at.Add(CursorTTL))
	if n := len(p.All()); n != 0 {
		t.Errorf("%d cursors left after CursorTTL", n)
	}
}

func TestACursorLeavesWithItsUser(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 1, RoleCacheTTL: 5 * time.Second, LeaseTTL: time.Minute})
	c.Store.SetRole("doc", "dave", RoleViewer)
	n, _ := c.Owner("doc")
	for _, u := range []string{"alice", "dave"} {
		if _, _, err := n.UpdateCursor("doc", u, "tab", 0, 1); err != nil {
			t.Fatal(err)
		}
	}
	if cs, seq := n.PresenceSince("doc", 1); len(cs) != 1 || cs[0].User != "dave" || seq != 2 {
		t.Fatalf("after sequence 1: %+v %d", cs, seq)
	}
	if cs, _ := n.PresenceSince("doc", 99); len(cs) != 2 {
		t.Errorf("a stream that remembers another count gets %+v, want everybody", cs)
	}
	c.Store.SetRole("doc", "dave", RoleNone)
	c.InvalidateRoles("doc")
	if cs, _, _ := n.Cursors("doc"); len(cs) != 1 || cs[0].User != "alice" {
		t.Errorf("after dave lost access: %+v", cs)
	}
	clock.Advance(CursorTTL)
	c.Tick()
	if cs, _, _ := n.Cursors("doc"); len(cs) != 0 {
		t.Errorf("after %s of silence: %+v", CursorTTL, cs)
	}
	if cs, seq := n.PresenceSince("nope", 3); cs != nil || seq != 3 {
		t.Errorf("a document that is not open: %+v %d", cs, seq)
	}
}

func TestRoleCacheDoesNotGrowWithStrangers(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 1, RoleCacheTTL: 5 * time.Second, LeaseTTL: time.Minute})
	n, _ := c.Owner("doc")
	for i := 0; i < 1000; i++ {
		if err := n.Authorize("doc", fmt.Sprintf("stranger-%d", i), ActRead); !errors.Is(err, ErrForbidden) {
			t.Fatal(err)
		}
	}
	if err := n.Authorize("doc", "alice", ActEdit); err != nil || len(n.roles) != 1 {
		t.Fatalf("%v, %d cached roles, want only alice's", err, len(n.roles))
	}
	c.Tick()
	clock.Advance(5 * time.Second)
	c.Tick()
	if len(n.roles) != 0 {
		t.Errorf("%d expired roles kept", len(n.roles))
	}
}

// Bug: comments were not fenced. A server that was paused past its lease
// could add a comment and overwrite the list with its own, older one.
func TestAPausedOldOwnerCannotOverwriteComments(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 2})
	old, _ := c.Owner("doc")
	lease, _ := old.Lease("doc")
	clock.Advance(3 * time.Second)
	c.Placement.SetDown(old.ID, true)
	nw, err := c.Owner("doc")
	if err != nil || nw == old {
		t.Fatal(err)
	}
	if err := c.Store.PutComments("doc", lease.Epoch, nil); !errors.Is(err, ErrFenced) {
		t.Fatalf("the old epoch still writes: %v", err)
	}
	if _, err := nw.AddComment("doc", "alice", 0, 1, "new"); err != nil {
		t.Fatal(err)
	}
	if _, err := old.AddComment("doc", "alice", 0, 1, "stale"); !errors.Is(err, ErrNotOwner) {
		t.Fatalf("the old owner accepts a comment after its lease: %v", err)
	}
	if cs := c.Store.Comments("doc"); len(cs) != 1 || cs[0].Text != "new" {
		t.Fatalf("stored comments: %+v", cs)
	}
}

func TestOnlyTheNewestSnapshotKeepsTheDeduplicationTable(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1, SnapshotEvery: 5, KeepLog: 2})
	submitN(t, c, "a", 15)
	snaps := c.Store.Snapshots("doc")
	for i, s := range snaps {
		if last := i == len(snaps)-1; (len(s.Seen) == 1) != last {
			t.Errorf("snapshot %d of %d (rev %d) has %d entries", i+1, len(snaps), s.Rev, len(s.Seen))
		}
	}
}

func TestCRDTWireFormHasNoEmptyFields(t *testing.T) {
	r := NewReplica("c1")
	ins, _ := r.Insert(0, 'a')
	del, _ := r.Delete(0)
	for op, want := range map[CRDTOp]string{
		ins: `{"k":105,"id":{"c":1,"s":"c1"},"n":1,"o":{"c":0,"s":""},"ch":97}`,
		del: `{"k":100,"id":{"c":2,"s":"c1"},"n":2,"t":{"c":1,"s":"c1"}}`,
	} {
		data, err := json.Marshal(op)
		if err != nil || string(data) != want {
			t.Errorf("%s, %v, want %s", data, err, want)
		}
		var back CRDTOp
		if err := json.Unmarshal(data, &back); err != nil || back != op {
			t.Errorf("read back %+v, %v, want %+v", back, err, op)
		}
	}
}

func TestADocumentWithHotLoadStaysWhereItIs(t *testing.T) {
	// Two full servers: the hot document is far below the average server.
	load := map[string]float64{"viral": 500}
	for i := 0; i < 100; i++ {
		load[fmt.Sprintf("doc%03d", i)] = 40
	}
	for _, hotLoad := range []float64{0, 375} {
		p := NewPlacement("n1", "n2")
		p.HotLoad = hotLoad
		on := p.Owner("viral")
		for d := range load { // everything on the hot document's server
			if d != "viral" {
				p.Pin(d, on)
			}
		}
		moves := p.Rebalance(load, 0.05, 100)
		if len(moves) == 0 || (p.Owner("viral") == on) != (hotLoad > 0) {
			t.Errorf("HotLoad %v: %d moves, the hot document went from %s to %s", hotLoad, len(moves), on, p.Owner("viral"))
		}
	}
}

// Two people press "restore" at the same time: the text must be the old one,
// not the old one twice.
func TestTwoRestoresAtOnceGiveTheOldTextOnce(t *testing.T) {
	for k := 0; k < 300; k++ {
		c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
		submitN(t, c, "a", 2)
		c.Store.SetRole("doc", "bob", RoleEditor)
		n, _ := c.Owner("doc")
		rev, _, _ := n.Read("doc")
		if _, _, err := n.Submit("doc", "alice", "z", 1, rev, DeleteAt(7, 0, 7)); err != nil {
			t.Fatal(err)
		}
		var wg sync.WaitGroup
		for _, u := range []string{"alice", "bob"} {
			wg.Add(1)
			go func() {
				defer wg.Done()
				if _, err := n.Restore("doc", u, 2); err != nil {
					t.Error(err)
				}
			}()
		}
		wg.Wait()
		if _, text, _ := n.Read("doc"); text != "hello!!" {
			t.Fatalf("round %d: %q", k, text)
		}
	}
}

type writerFunc func([]byte) (int, error)

func (f writerFunc) Write(p []byte) (int, error) { return f(p) }

// Bug: metrics were written to the client while each counter's lock was
// held, so one scraper that did not read stopped every request.
func TestMetricsAreWrittenWithoutALock(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("c_total", "help", "a")
	h := r.NewHistogram("h_seconds", "help", nil)
	done := make(chan struct{})
	go func() {
		defer close(done)
		r.WritePrometheus(writerFunc(func(p []byte) (int, error) {
			c.Inc("x") // blocks for ever if the lock is held while writing
			h.Observe(1)
			return len(p), nil
		}))
	}()
	select {
	case <-done:
	case <-time.After(20 * time.Second):
		t.Fatal("a counter's lock is held while the metrics are written out")
	}
}

func TestAPanicInAHandlerIsA500(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
	logs := &bytes.Buffer{}
	s := NewServer(c, slog.New(slog.NewJSONHandler(logs, nil)))
	w := httptest.NewRecorder()
	s.wrap("read", func(http.ResponseWriter, *http.Request) { panic("boom") }).ServeHTTP(w, httptest.NewRequest("GET", "/x", nil))
	if w.Code != 500 || strings.Contains(w.Body.String(), "boom") || !strings.Contains(logs.String(), "boom") {
		t.Errorf("answer %d %s, log %s", w.Code, w.Body, logs)
	}
	if s.m.Requests.Value("read", "500") != 1 {
		t.Error("the 500 was not counted")
	}
}

func TestABodyThatDoesNotArriveIsGivenUp(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
	s := NewServer(c, nil)
	s.bodyTime = 50 * time.Millisecond
	ts := httptest.NewServer(s.Handler())
	defer ts.Close()
	conn, err := net.Dial("tcp", ts.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprint(conn, "POST /docs/doc/ops HTTP/1.1\r\nHost: x\r\nX-User: alice\r\nContent-Length: 1000\r\n\r\n{")
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil || resp.StatusCode != 408 {
		t.Fatalf("%+v, %v, want 408", resp, err)
	}
}

func TestStopEndsEveryWait(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
	s := NewServer(c, nil)
	ts := httptest.NewServer(s.Handler())
	defer ts.Close()
	paths := []string{"/docs/doc/ops?since=0&wait_ms=25000", "/docs/doc/view?since=0&wait_ms=25000",
		"/crdt/doc/ops?since=0&wait_ms=25000", "/docs/doc/events?since=0"}
	answers := make(chan string, len(paths))
	started := time.Now()
	for _, p := range paths {
		go func() {
			req, _ := http.NewRequest("GET", ts.URL+p, nil)
			req.Header.Set("X-User", "alice")
			resp, err := http.DefaultClient.Do(req)
			if err != nil {
				answers <- p + ": " + err.Error()
				return
			}
			defer resp.Body.Close()
			b, err := io.ReadAll(resp.Body)
			if err != nil || resp.StatusCode != 200 || (len(b) == 0 && !strings.Contains(p, "events")) {
				answers <- fmt.Sprintf("%s: %d %q %v", p, resp.StatusCode, b, err)
				return
			}
			answers <- ""
		}()
	}
	s.Stop()
	s.Stop() // twice is fine
	for range paths {
		if a := <-answers; a != "" {
			t.Error(a)
		}
	}
	if d := time.Since(started); d > 20*time.Second {
		t.Errorf("the waits went on for %s", d)
	}
}

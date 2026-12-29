//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// collaborative-editing lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
	"tutorials/system-design/full-systems/collaborative-editing/internal/scenarios"
	"tutorials/system-design/full-systems/collaborative-editing/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

func cluster(t *testing.T, cfg collab.ClusterConfig, text string) (*collab.Cluster, *collab.ManualClock) {
	t.Helper()
	clock := collab.NewManualClock(collab.Epoch)
	cfg.Clock = clock
	cfg.LeaseTTL = 2 * time.Second
	c := collab.NewCluster(cfg)
	if err := c.Create("doc", "alice", text); err != nil {
		t.Fatal(err)
	}
	return c, clock
}

func owner(t *testing.T, c *collab.Cluster) *collab.Node {
	t.Helper()
	n, err := c.Owner("doc")
	if err != nil {
		t.Fatal(err)
	}
	return n
}

func appendBang(t *testing.T, c *collab.Cluster, client string, from, to int) {
	t.Helper()
	for i := from; i <= to; i++ {
		n := owner(t, c)
		rev, text, _ := n.Read("doc")
		l := len([]rune(text))
		if _, _, err := n.Submit("doc", "alice", client, i, rev, collab.InsertAt(l, l, "!")); err != nil {
			t.Fatal(err)
		}
	}
}

// Bug: on an insert-insert tie at the same position each side let the
// other's insert go first, so alice ended with "aYXbc" and bob with "aXYbc"
// and they never reconciled. The tie must be broken the same way on both
// sides (the op the server orders later is placed in front); the property
// test (TP1) on random pairs is what catches this class of bug.
func TestRegression_BrokenTransformDivergesOnInsertTie(t *testing.T) {
	a, b := collab.InsertAt(3, 1, "X"), collab.InsertAt(3, 1, "Y")
	for _, tc := range []struct {
		tf   collab.TransformFunc
		same bool
	}{{collab.Transform, true}, {collab.TransformBroken, false}} {
		a2, b2, err := tc.tf(a, b)
		if err != nil {
			t.Fatal(err)
		}
		x, _ := collab.Apply("abc", a)
		x, _ = collab.Apply(x, b2)
		y, _ := collab.Apply("abc", b)
		y, _ = collab.Apply(y, a2)
		if (x == y) != tc.same {
			t.Fatalf("sites %q and %q", x, y)
		}
	}
}

// Bug: the server acknowledged an op before writing it to the op log
// (flushing every tick to save writes). A crash between the ack and the
// flush lost ops their authors had seen confirmed, and every client past
// the lost revision got 409 and had to reload.
func TestRegression_AckBeforeLogLosesAcknowledgedOps(t *testing.T) {
	for _, bug := range []bool{false, true} {
		c, clock := cluster(t, collab.ClusterConfig{Nodes: 2, AckBeforeLog: bug}, "hello")
		appendBang(t, c, "a", 1, 4)
		c.Tick()
		appendBang(t, c, "b", 1, 3)
		lost, _ := c.Crash(owner(t, c).ID)
		clock.Advance(3 * time.Second)
		rev, _, _ := owner(t, c).Read("doc")
		if bug && (len(lost) != 3 || rev != 4) {
			t.Fatalf("bug mode: lost %d, rev %d", len(lost), rev)
		}
		if !bug && (len(lost) != 0 || rev != 7) {
			t.Fatalf("log before ack lost %d acked ops (rev %d)", len(lost), rev)
		}
	}
}

// Bug: the snapshot held the text but not the (client, seq) table. After a
// failover the new owner loaded from that snapshot, a client resent the op
// whose ack it never got, and the op was applied twice.
func TestRegression_ResendAfterFailoverFromSnapshotIsNotAppliedTwice(t *testing.T) {
	c, clock := cluster(t, collab.ClusterConfig{Nodes: 3, SnapshotEvery: 5, KeepLog: 2}, "hello")
	appendBang(t, c, "a", 1, 10)
	c.Crash(owner(t, c).ID)
	clock.Advance(2 * time.Second)
	n := owner(t, c)
	e, dup, err := n.Submit("doc", "alice", "a", 10, 9, collab.InsertAt(14, 14, "!"))
	if err != nil || !dup || e.Rev != 10 {
		t.Fatalf("resend: %+v dup %v err %v", e, dup, err)
	}
	if _, text, _ := n.Read("doc"); text != "hello!!!!!!!!!!" {
		t.Fatalf("text %q", text)
	}
}

// Bug: tombstones were dropped as soon as every replica had reported the
// delete. An insert made before its author saw the delete, naming the
// tombstone as its origin, then either waited forever for a missing origin
// or, when it had already arrived, a later concurrent insert landed in a
// different place on the replica that had purged. Safe GC also waits for
// the tombstone's children to be stable.
func TestRegression_NaiveTombstoneGCDiverges(t *testing.T) {
	for _, inFlight := range []bool{false, true} {
		if s := scenarios.RunGCScript(collab.GCSafe, inFlight); !s.Converged || s.PurgedLate == 0 {
			t.Fatalf("safe GC (in flight %v): %+v", inFlight, s)
		}
		if s := scenarios.RunGCScript(collab.GCNaive, inFlight); s.Converged {
			t.Fatalf("naive GC converged (in flight %v); the scenario no longer shows the bug: %+v", inFlight, s)
		}
	}
}

// Bug: the role was read when the client connected and cached for the
// session. An editor downgraded to viewer kept editing until reconnecting.
func TestRegression_RoleCheckedOnlyAtConnectLetsDowngradedEditorEdit(t *testing.T) {
	for _, ttl := range []time.Duration{0, 5 * time.Second, -1} {
		c, _ := cluster(t, collab.ClusterConfig{Nodes: 1, RoleCacheTTL: ttl}, "hi")
		_ = c.Store.SetRole("doc", "bob", collab.RoleEditor)
		n := owner(t, c)
		if _, _, err := n.Submit("doc", "bob", "b", 1, 0, collab.InsertAt(2, 0, "B")); err != nil {
			t.Fatal(err)
		}
		_ = c.Store.SetRole("doc", "bob", collab.RoleViewer)
		n.InvalidateRoles("doc")
		_, _, err := n.Submit("doc", "bob", "b", 2, 1, collab.InsertAt(3, 0, "B"))
		if ttl >= 0 && !errors.Is(err, collab.ErrForbidden) {
			t.Fatalf("ttl %v: downgraded editor still edits: %v", ttl, err)
		}
		if ttl < 0 && err != nil {
			t.Fatalf("the bug mode should still show the bug: %v", err)
		}
	}
}

// Bug: the log did not check the lease epoch. An owner paused past its
// lease (GC pause, VM migration) woke up and appended an op at a revision
// the new owner had already written: two histories in one log, and the
// next load failed.
func TestRegression_UnfencedLogAllowsSplitBrain(t *testing.T) {
	for _, unfenced := range []bool{false, true} {
		c, clock := cluster(t, collab.ClusterConfig{Nodes: 2, Unfenced: unfenced}, "hello")
		old := owner(t, c)
		l, _ := old.Lease("doc")
		clock.Advance(3 * time.Second)
		c.Placement.SetDown(old.ID, true)
		if _, _, err := owner(t, c).Submit("doc", "alice", "x", 1, 0, collab.InsertAt(5, 5, "!")); err != nil {
			t.Fatal(err)
		}
		err := c.Store.Append("doc", l.Epoch, collab.Entry{Rev: 1, Client: "y", Seq: 1, Op: collab.InsertAt(5, 0, "?")})
		if !unfenced && !errors.Is(err, collab.ErrFenced) {
			t.Fatalf("stale owner not fenced: %v", err)
		}
		snap, tail, _ := c.Store.Load("doc")
		_, lerr := collab.LoadDocument("doc", snap, tail)
		if unfenced != (lerr != nil) {
			t.Fatalf("unfenced %v: load error %v", unfenced, lerr)
		}
	}
}

// Bug: a document moved to another server (rebalancing) was loaded from its
// newest snapshot only, so its history started there and every client a few
// revisions behind got 410 and had to reload. The new owner now also loads
// the retention window before the snapshot.
func TestRegression_MovedDocumentKeepsRecentHistoryForClientsBehind(t *testing.T) {
	c, _ := cluster(t, collab.ClusterConfig{Nodes: 2, SnapshotEvery: 10, KeepLog: 20}, "hello")
	appendBang(t, c, "a", 1, 12)
	from := owner(t, c)
	to := "n1"
	if from.ID == "n1" {
		to = "n2"
	}
	if err := c.Move("doc", to); err != nil {
		t.Fatal(err)
	}
	n := owner(t, c)
	// A client still on revision 8 (before the snapshot at 12) sends an op.
	if _, _, err := n.Submit("doc", "alice", "late", 1, 8, collab.InsertAt(13, 0, ">")); err != nil {
		t.Fatalf("client 4 revisions behind rejected after the move: %v", err)
	}
}

// Bug: comment anchors were moved with "inserts at the anchor go after it",
// so text typed right before a commented word pushed the word away from the
// comment ("good" became "real" when "really " was typed before it).
func TestRegression_CommentOnWordStaysOnWordWhenTextIsTypedAtAnchor(t *testing.T) {
	g := scenarios.PersistenceHistory()
	cm := g["comments"].(map[string]any)
	if cm["anchored_word"] != cm["anchored_word_after"] || cm["pos_after_move_to_n2"] != cm["pos_after_edits"] {
		t.Fatalf("comment drifted: %+v", cm)
	}
}

// Bug: a client back from a long offline stretch got 410 (history
// compacted) and the only option was to reload, throwing away what was
// typed offline. Rebase keeps it.
func TestRegression_RebaseAfterCompactionKeepsOfflineWork(t *testing.T) {
	o := scenarios.SessionsOfflineUndo()["offline_past_compaction"].(map[string]any)
	if o["resend_of_first_op"] != "410 too old" || o["converged"] != true || o["alice_text_intact"] != true {
		t.Fatalf("%+v", o)
	}
	if !strings.Contains(o["recovery"].(string), "rebase") {
		t.Fatalf("%+v", o)
	}
}

// Bug: a planned move wrote a snapshot but not the comments moved up to it.
// With a log shorter than the edits since the comment was made, the new
// owner could not move the anchor forward and silently kept the old one.
func TestRegression_CommentKeepsItsWordAfterAMoveWithAShortLog(t *testing.T) {
	c, _ := cluster(t, collab.ClusterConfig{Nodes: 2, SnapshotEvery: 100, KeepLog: 50}, "The plan is good.")
	n := owner(t, c)
	if _, err := n.AddComment("doc", "alice", 0, 12, "why?"); err != nil {
		t.Fatal(err)
	}
	for i := 1; i <= 80; i++ {
		if _, _, err := n.Submit("doc", "alice", "a", i, i-1, collab.InsertAt(16+i, 0, ">")); err != nil {
			t.Fatal(err)
		}
	}
	to := map[string]string{"n1": "n2", "n2": "n1"}[n.ID]
	if err := c.Move("doc", to); err != nil {
		t.Fatal(err)
	}
	cs, err := owner(t, c).Comments("doc")
	if err != nil || len(cs) != 1 {
		t.Fatalf("%+v, %v", cs, err)
	}
	if _, text, _ := owner(t, c).Read("doc"); text[cs[0].Pos:cs[0].Pos+4] != "good" {
		t.Fatalf("the comment on \"good\" is now on %q (position %d)", text[cs[0].Pos:cs[0].Pos+4], cs[0].Pos)
	}
}

// Bug: "hot" meant more load than an average server. On 4 and 8 well filled
// servers the viral document was below that, so the rebalancer moved it: the
// one move that pauses 500 people.
func TestRegression_RebalancingNeverMovesTheViralDocument(t *testing.T) {
	w := sim.DefaultPlacementWorkload()
	for _, r := range sim.RunPlacementAll(w) {
		if r.ViralMoved || r.Moves == 0 {
			t.Errorf("%d servers: %d moves, the viral document moved: %v", r.Nodes, r.Moves, r.ViralMoved)
		}
	}
}

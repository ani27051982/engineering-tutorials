// Scenarios 3 to 6: sessions (presence, offline, undo, permissions),
// persistence and history, failover and partitions, and the viral
// document's fan-out arithmetic with partitioning.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"encoding/json"
	"errors"
	"fmt"
	"math/rand"
	"sort"
	"strings"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
	"tutorials/system-design/full-systems/collaborative-editing/internal/sim"
)

func newCluster(cfg collab.ClusterConfig, text string) (*collab.Cluster, *collab.ManualClock) {
	clock := collab.NewManualClock(collab.Epoch)
	cfg.Clock = clock
	if cfg.LeaseTTL == 0 {
		cfg.LeaseTTL = 2 * time.Second
	}
	c := collab.NewCluster(cfg)
	if err := c.Create("doc", "alice", text); err != nil {
		panic(err)
	}
	return c, clock
}

func owner(c *collab.Cluster) *collab.Node {
	return must(c.Owner("doc"))
}

func errName(err error) string {
	switch {
	case err == nil:
		return "ok"
	case errors.Is(err, collab.ErrForbidden):
		return "403 forbidden"
	case errors.Is(err, collab.ErrTooOld):
		return "410 too old"
	case errors.Is(err, collab.ErrFuture):
		return "409 future revision"
	case errors.Is(err, collab.ErrFenced), errors.Is(err, collab.ErrConflict):
		return "fenced"
	}
	return err.Error()
}

// syncClient feeds the server's stream to a client until it is caught up
// and submits whatever the client sends back.
func syncClient(n *collab.Node, c *collab.Client, user string) {
	for {
		es, _, _, err := n.Since("doc", c.Rev)
		if err != nil {
			panic(err)
		}
		if len(es) == 0 {
			return
		}
		for _, e := range es {
			out := must(c.Receive(e.Rev, e.Client, e.Seq, e.Op))
			if out != nil {
				must3(n.Submit("doc", user, out.Client, out.Seq, out.BaseRev, out.Op))
			}
		}
	}
}

// ---------------------------------------------------------------------------
// 3. Sessions: presence throttling, offline and reconnect, undo, permissions.

// SessionsOfflineUndo is worked example 3.
func SessionsOfflineUndo() map[string]any {
	// Presence: 20 editors move their cursor 100 times a second for one
	// second; the owner ticks every 50 ms.
	p := collab.NewPresence(100 * time.Millisecond)
	at := collab.Epoch
	immediate, batched, batches := 0, 0, 0
	for ms := 0; ms < 1000; ms += 10 {
		for e := 0; e < 20; e++ {
			if p.Update(fmt.Sprintf("e%02d", e), fmt.Sprintf("u%02d", e), ms, at) {
				immediate++
			}
		}
		at = at.Add(10 * time.Millisecond)
		if ms%50 == 40 {
			if b := p.Flush(at); len(b) > 0 {
				batched += len(b)
				batches++
			}
		}
	}
	presence := map[string]any{"editors": 20, "moves_per_s_each": 100, "interval_ms": 100, "tick_ms": 50,
		"moves_received": p.Updates, "cursor_updates_sent": p.Sent, "sent_at_once": immediate, "sent_in_tick_batches": batched,
		"coalesced": p.Coalesced, "messages_to_other_editors_unthrottled": p.Updates * 19,
		"messages_to_other_editors_throttled": immediate*19 + batches*19}

	offline := func(remoteOps int) map[string]any {
		c, _ := newCluster(collab.ClusterConfig{Nodes: 1, SnapshotEvery: 100, KeepLog: 200}, "Notes:\n")
		n := owner(c)
		alice := collab.NewClient("alice", 0, "Notes:\n")
		rng := rand.New(rand.NewSource(int64(remoteOps)))
		// Alice is on a train: 200 keystrokes, nothing reaches the server.
		var first *collab.Outgoing
		typed := ""
		for i := 0; i < 200; i++ {
			ch := string(rune('a' + i%26))
			if i%20 == 19 {
				ch = "\n"
			}
			typed += ch
			o := must(alice.Local(collab.InsertAt(len(alice.Text), len(alice.Text), ch)))
			if o != nil {
				first = o
			}
		}
		// Bob keeps editing the top of the document meanwhile.
		bobText := 0
		for i := 1; i <= remoteOps; i++ {
			rev, text, _ := n.Read("doc")
			pos := rng.Intn(8)
			must3(n.Submit("doc", "alice", "bob", i, rev, collab.InsertAt(len([]rune(text)), pos, "b")))
			bobText++
		}
		res := map[string]any{"alice_keystrokes_offline": 200, "bob_ops_meanwhile": remoteOps,
			"client_state_when_offline": string(alice.State())}
		before := n.Transforms()
		_, _, err := n.Submit("doc", "alice", first.Client, first.Seq, first.BaseRev, first.Op)
		res["resend_of_first_op"] = errName(err)
		if errors.Is(err, collab.ErrTooOld) {
			rev, text, _ := n.Read("doc")
			out := must(alice.Rebase(rev, text))
			b, _ := json.Marshal(out.Op)
			res["recovery"] = "GET the document, rebase the offline work on a diff of base text to current text, send one op"
			res["rebased_op_bytes"] = len(b)
			must3(n.Submit("doc", "alice", out.Client, out.Seq, out.BaseRev, out.Op))
			syncClient(n, alice, "alice")
		} else {
			res["recovery"] = "resend the outstanding op, catch up on the stream, then send the buffered keystrokes as one composed op"
			res["server_transforms_for_first_op"] = n.Transforms() - before
			cb := alice.Transforms
			syncClient(n, alice, "alice")
			res["client_transforms_during_catch_up"] = alice.Transforms - cb
			res["client_transforms_per_remote_op"] = (alice.Transforms - cb) / remoteOps
			res["of_which_undo_stack_entries"] = alice.UndoLimit
		}
		_, final, _ := n.Read("doc")
		kept, trimmed := c.Store.LogStats("doc")
		res["log_kept_entries"], res["log_compacted_up_to"] = kept, trimmed
		res["converged"] = string(alice.Text) == final && alice.State() == collab.Synchronized
		res["alice_text_intact"] = strings.Contains(strings.ReplaceAll(final, "b", ""), strings.ReplaceAll(typed, "b", ""))
		res["bob_chars_present"] = strings.Count(final, "b") >= bobText
		res["final_chars"] = len([]rune(final))
		return res
	}

	// Undo is per user.
	doc := collab.NewDocument("d", 0, "")
	alice, bob := collab.NewClient("alice", 0, ""), collab.NewClient("bob", 0, "")
	var undo []traceStep
	submit := func(o *collab.Outgoing) {
		if o != nil {
			must3(doc.Submit(o.Client, "", o.Seq, o.BaseRev, o.Op, time.Time{}, nil))
		}
	}
	sync := func(c *collab.Client) {
		for {
			es, _ := doc.Since(c.Rev)
			if len(es) == 0 {
				return
			}
			submit(must(c.Receive(es[0].Rev, es[0].Client, es[0].Seq, es[0].Op)))
		}
	}
	step := func(name string, o *collab.Outgoing) {
		submit(o)
		sync(alice)
		sync(bob)
		undo = append(undo, traceStep{Step: name, Text: doc.Text()})
	}
	step("alice types Hello", must(alice.Local(collab.InsertAt(0, 0, "Hello"))))
	step("bob types ' world' after it", must(bob.Local(collab.InsertAt(5, 5, " world"))))
	step("bob types '!' at the end", must(bob.Local(collab.InsertAt(11, 11, "!"))))
	step("alice presses undo", must(alice.Undo()))
	step("alice presses redo", must(alice.Redo()))
	step("bob presses undo", must(bob.Undo()))

	// Permissions, in three role-check modes.
	perms := []map[string]any{}
	for _, mode := range []struct {
		name string
		ttl  time.Duration
	}{{"checked on every op (no cache)", 0}, {"cached 5 s, invalidated on share change", 5 * time.Second}, {"checked at connect only (bug)", -1}} {
		c, _ := newCluster(collab.ClusterConfig{Nodes: 1, RoleCacheTTL: mode.ttl}, "hello")
		for u, r := range map[string]collab.Role{"bob": collab.RoleEditor, "carol": collab.RoleCommenter, "dave": collab.RoleViewer} {
			_ = c.Store.SetRole("doc", u, r)
		}
		n := owner(c)
		row := map[string]any{"mode": mode.name}
		_, _, err := n.Submit("doc", "bob", "b", 1, 0, collab.InsertAt(5, 0, "B"))
		row["bob_editor_edits"] = errName(err)
		_, _, err = n.Submit("doc", "carol", "c", 1, 1, collab.InsertAt(6, 0, "C"))
		row["carol_commenter_edits"] = errName(err)
		_, err = n.AddComment("doc", "carol", 1, 2, "nice")
		row["carol_comments"] = errName(err)
		_, _, err = n.Submit("doc", "dave", "d", 1, 1, collab.InsertAt(6, 0, "D"))
		row["dave_viewer_edits"] = errName(err)
		_, _, err = n.Submit("doc", "mallory", "m", 1, 1, collab.InsertAt(6, 0, "M"))
		row["mallory_no_role_edits"] = errName(err)
		_ = c.Store.SetRole("doc", "bob", collab.RoleViewer)
		n.InvalidateRoles("doc")
		_, _, err = n.Submit("doc", "bob", "b", 2, 1, collab.InsertAt(6, 0, "B"))
		row["bob_after_downgrade_to_viewer"] = errName(err)
		perms = append(perms, row)
	}

	return map[string]any{
		"presence":                presence,
		"offline_short":           offline(150),
		"offline_past_compaction": offline(1000),
		"undo_per_user":           undo,
		"permissions":             perms,
	}
}

// ---------------------------------------------------------------------------
// 4. Persistence: op log, snapshots, compaction, history, restore, comments.

// PersistenceHistory is worked example 4.
func PersistenceHistory() map[string]any {
	c, _ := newCluster(collab.ClusterConfig{Nodes: 1, SnapshotEvery: 100, KeepLog: 150}, "")
	n := owner(c)
	rng := rand.New(rand.NewSource(9))
	words := []string{"the ", "doc ", "edit ", "server ", "log ", "op "}
	const total = 1040
	for i := 1; i <= total; i++ {
		rev, text, _ := n.Read("doc")
		l := len([]rune(text))
		var op collab.Op
		if l > 20 && rng.Intn(4) == 0 {
			op = collab.DeleteAt(l, rng.Intn(l-3), 3)
		} else {
			op = collab.InsertAt(l, rng.Intn(l+1), words[rng.Intn(len(words))])
		}
		user := []string{"alice", "bob"}[i%2]
		_ = c.Store.SetRole("doc", "bob", collab.RoleEditor)
		must3(n.Submit("doc", user, user, i/2+1, rev, op))
	}
	appends, entries, bytes := c.Store.Totals()
	kept, trimmed := c.Store.LogStats("doc")
	snap, tail, _ := c.Store.Load("doc")
	var snapRevs []int
	snapBytes := 0
	for _, s := range c.Store.Snapshots("doc") {
		snapRevs = append(snapRevs, s.Rev)
		snapBytes += len(s.Text)
	}
	_, cur, _ := n.Read("doc")
	storage := map[string]any{"ops": total, "snapshot_every": 100, "keep_log": 150,
		"log_appends": appends, "log_entries_written": entries, "log_bytes_written": bytes,
		"avg_entry_bytes":  round2(float64(bytes) / float64(entries)),
		"log_entries_kept": kept, "log_compacted_up_to": trimmed, "snapshots": snapRevs, "snapshot_bytes_total": snapBytes,
		"current_chars": len([]rune(cur)),
		"load_reads":    fmt.Sprintf("snapshot at %d + %d log entries (instead of replaying %d)", snap.Rev, len(tail), total)}

	history := []map[string]any{}
	for _, rev := range []int{0, 300, 350, 870, 960, total} {
		text, err := c.Store.TextAt("doc", rev)
		row := map[string]any{"rev": rev, "result": errName(err)}
		if err == nil {
			row["chars"] = len([]rune(text))
		}
		history = append(history, row)
	}

	// Restore revision 300 while bob, who has seen revision 1000, types.
	old, _ := c.Store.TextAt("doc", 300)
	bobOp := collab.InsertAt(len([]rune(cur)), 0, "BOB:")
	e := must(n.Restore("doc", "alice", 300))
	be, _ := must3(n.Submit("doc", "bob", "bob", 999, total, bobOp))
	_, after, _ := n.Read("doc")
	restore := map[string]any{"restored_to": 300, "restore_is_new_revision": e.Rev, "bob_op_based_on": total,
		"bob_op_landed_as": be.Rev, "text_is_rev_300_plus_bobs_edit": after == "BOB:"+old,
		"history_before_restore_still_readable": func() bool { _, err := c.Store.TextAt("doc", total); return err == nil }()}

	// Comments are anchored to a position that moves with edits.
	cc, _ := newCluster(collab.ClusterConfig{Nodes: 1, SnapshotEvery: 2}, "The plan is good.")
	_ = cc.Store.SetRole("doc", "carol", collab.RoleCommenter)
	cn := owner(cc)
	cm := must(cn.AddComment("doc", "carol", 0, 12, "why?"))
	must3(cn.Submit("doc", "alice", "a", 1, 0, collab.InsertAt(17, 0, "Update: ")))
	must3(cn.Submit("doc", "alice", "a", 2, 1, collab.InsertAt(25, 20, "really ")))
	cms := must(cn.Comments("doc"))
	_, ctext, _ := cn.Read("doc")
	// Reload on another node: the anchor survives a snapshot and a move.
	cc.AddNode("n2")
	_ = cc.Move("doc", "n2")
	moved := must(owner(cc).Comments("doc"))
	anchor := func(t string, pos int) string { r := []rune(t); return string(r[pos:min(pos+4, len(r))]) }
	comments := map[string]any{"text_at_comment": "The plan is good.", "comment_pos": cm.Pos, "anchored_word": anchor("The plan is good.", cm.Pos),
		"text_after_edits": ctext, "pos_after_edits": cms[0].Pos, "anchored_word_after": anchor(ctext, cms[0].Pos),
		"pos_after_move_to_n2": moved[0].Pos}

	return map[string]any{"storage": storage, "version_history": history, "restore": restore, "comments": comments}
}

// ---------------------------------------------------------------------------
// 5. Failover, the ack-before-log bug, fencing, partitions.

// FailoverPartition is worked example 5.
func FailoverPartition() map[string]any {
	submitN := func(c *collab.Cluster, client string, from, to int) {
		for i := from; i <= to; i++ {
			n := owner(c)
			rev, text, _ := n.Read("doc")
			l := len([]rune(text))
			must3(n.Submit("doc", "alice", client, i, rev, collab.InsertAt(l, l, "!")))
		}
	}
	// Log before ack.
	c, clock := newCluster(collab.ClusterConfig{Nodes: 3, SnapshotEvery: 5}, "hello")
	submitN(c, "a", 1, 10)
	old := owner(c)
	lost := must(c.Crash(old.ID))
	_, err := c.Owner("doc")
	var un *collab.ErrUnavailable
	retry := 0.0
	if errors.As(err, &un) {
		retry = un.RetryAfter.Seconds()
	}
	clock.Advance(2 * time.Second)
	nw := owner(c)
	rev, text, _ := nw.Read("doc")
	l, _ := nw.Lease("doc")
	e, dup, err := nw.Submit("doc", "alice", "a", 10, 9, collab.InsertAt(14, 14, "!"))
	safe := map[string]any{"acked_ops": 10, "crashed": old.ID, "acked_but_not_logged": len(lost), "first_retry_after_s": retry,
		"new_owner": nw.ID, "new_epoch": l.Epoch, "rev_after_failover": rev, "text_after_failover": text,
		"resend_of_op_10": map[string]any{"result": errName(err), "duplicate": dup, "answered_with_rev": e.Rev}}

	// Ack before log (the bug).
	c2, clock2 := newCluster(collab.ClusterConfig{Nodes: 2, AckBeforeLog: true}, "hello")
	submitN(c2, "a", 1, 4)
	c2.Tick()
	submitN(c2, "b", 1, 3)
	lost2 := must(c2.Crash(owner(c2).ID))
	clock2.Advance(3 * time.Second)
	n2 := owner(c2)
	rev2, text2, _ := n2.Read("doc")
	_, _, err2 := n2.Submit("doc", "alice", "b", 4, 7, collab.InsertAt(12, 0, "x"))
	bug := map[string]any{"acked_ops": 7, "flushed_before_crash": 4, "lost_acked_ops": len(lost2), "rev_after_failover": rev2,
		"text_after_failover": text2, "client_that_saw_rev_7_sends": errName(err2),
		"what_users_see": "three edits they saw confirmed vanish; every client past rev 4 must reload"}

	// Fencing: a paused old owner writes after a new owner took over.
	fence := func(unfenced bool) map[string]any {
		c, clock := newCluster(collab.ClusterConfig{Nodes: 2, Unfenced: unfenced}, "hello")
		oldN := owner(c)
		oldLease, _ := oldN.Lease("doc")
		clock.Advance(3 * time.Second) // the old owner is paused past its lease
		c.Placement.SetDown(oldN.ID, true)
		newN := owner(c)
		must3(newN.Submit("doc", "alice", "x", 1, 0, collab.InsertAt(5, 5, " world")))
		// The old owner wakes up and writes the op it accepted before the pause.
		werr := c.Store.Append("doc", oldLease.Epoch, collab.Entry{Rev: 1, Client: "y", Seq: 1, Op: collab.InsertAt(5, 0, "OLD ")})
		res := map[string]any{"unfenced": unfenced, "old_epoch": oldLease.Epoch, "stale_write": errName(werr)}
		entries, _ := c.Store.ReadFrom("doc", 0)
		var revs []int
		for _, e := range entries {
			revs = append(revs, e.Rev)
		}
		res["log_revisions"] = revs
		// Replay the log the way the next owner would.
		snap, tail, _ := c.Store.Load("doc")
		if _, err := collab.LoadDocument("doc", snap, tail); err != nil {
			res["next_load"] = "fails: " + err.Error()
		} else {
			res["next_load"] = "ok"
		}
		return res
	}

	// Partitions: what each user sees.
	var partitions []map[string]any
	{ // Bob's laptop loses the server (OT, central order).
		c, _ := newCluster(collab.ClusterConfig{Nodes: 1}, "Agenda: ")
		n := owner(c)
		_ = c.Store.SetRole("doc", "bob", collab.RoleEditor)
		alice, bob := collab.NewClient("alice", 0, "Agenda: "), collab.NewClient("bob", 0, "Agenda: ")
		var bobOut []*collab.Outgoing
		for _, s := range []string{"budget", ", hiring"} {
			o := must(bob.Local(collab.InsertAt(len(bob.Text), len(bob.Text), s)))
			if o != nil {
				bobOut = append(bobOut, o)
			}
		}
		o := must(alice.Local(collab.InsertAt(8, 0, "Q3 ")))
		must3(n.Submit("doc", "alice", o.Client, o.Seq, o.BaseRev, o.Op))
		syncClient(n, alice, "alice")
		during := map[string]string{"alice": string(alice.Text), "bob": string(bob.Text)}
		for _, o := range bobOut {
			must3(n.Submit("doc", "bob", o.Client, o.Seq, o.BaseRev, o.Op))
		}
		syncClient(n, bob, "bob")
		syncClient(n, alice, "alice")
		_, final, _ := n.Read("doc")
		partitions = append(partitions, map[string]any{"case": "OT: bob's laptop cut off from the owner",
			"during": during, "bob_state_during": "AwaitingConfirm (one op in flight, the rest buffered)",
			"after_heal": final, "converged": string(alice.Text) == final && string(bob.Text) == final})
	}
	{ // The owner is cut off from the lease table and the log.
		c, clock := newCluster(collab.ClusterConfig{Nodes: 2}, "x")
		oldN := owner(c)
		c.Store.FailNextAppends(1)
		_, _, errLog := oldN.Submit("doc", "alice", "a", 1, 0, collab.InsertAt(1, 1, "y"))
		clock.Advance(2 * time.Second)
		_, _, errLease := oldN.Submit("doc", "alice", "a", 1, 0, collab.InsertAt(1, 1, "y"))
		c.Placement.SetDown(oldN.ID, true)
		newN := owner(c)
		_, _, errNew := newN.Submit("doc", "alice", "a", 1, 0, collab.InsertAt(1, 1, "y"))
		partitions = append(partitions, map[string]any{"case": "owner node cut off from the log and lease table",
			"write_while_log_unreachable": errName(errLog), "write_after_lease_ttl_on_old_owner": strings.SplitN(errName(errLease), ":", 2)[0],
			"write_on_new_owner_after_ttl": errName(errNew), "new_owner": newN.ID,
			"what_users_see": "edits stay local and pending (never acked) for up to the lease TTL, then flow to the new owner"})
	}
	{ // CRDT: bob and carol on the same office LAN, both cut off from the server.
		A, B, C := collab.NewReplica("alice"), collab.NewReplica("bob"), collab.NewReplica("carol")
		init := must(A.InsertString(0, "Plan: "))
		for _, op := range init {
			B.Receive(op)
			C.Receive(op)
		}
		var office, remote []collab.CRDTOp
		office = append(office, must(B.InsertString(B.Len(), "ship"))...)
		for _, op := range office {
			C.Receive(op)
		}
		more := must(C.InsertString(C.Len(), " friday"))
		for _, op := range more {
			B.Receive(op)
		}
		office = append(office, more...)
		remote = append(remote, must(A.InsertString(0, "Draft "))...)
		during := map[string]string{"alice": A.Text(), "bob": B.Text(), "carol": C.Text()}
		for _, op := range office {
			A.Receive(op)
		}
		for _, op := range remote {
			B.Receive(op)
			C.Receive(op)
		}
		partitions = append(partitions, map[string]any{"case": "CRDT: bob and carol (same LAN) cut off from the server and alice",
			"during": during, "after_heal": A.Text(), "converged": A.Text() == B.Text() && B.Text() == C.Text()})
	}

	return map[string]any{"log_before_ack": safe, "ack_before_log_bug": bug,
		"fenced_stale_owner": fence(false), "unfenced_stale_owner_bug": fence(true), "partitions": partitions}
}

// ---------------------------------------------------------------------------
// 6. The viral document: fan-out arithmetic and partitioning.

// ScaleViralDoc is worked example 6.
func ScaleViralDoc() map[string]any {
	w := sim.DefaultViralWorkload()
	E, V := float64(w.Editors), float64(w.Viewers)
	ops, cursors := E*w.EditsPerS, E*w.CursorsPerS
	ticks := 1000 / w.TickMs
	throttledCursors := E * min(w.CursorsPerS, 1000/100.0) // 100 ms interval
	fan := map[string]any{
		"ops_per_s": ops, "cursor_moves_per_s": cursors,
		"naive_messages_per_s":   (ops + cursors) * (E - 1 + V),
		"batched_messages_per_s": ticks * (E - 1 + V),
		"batched_ops_per_batch":  ops / ticks, "batched_cursors_per_batch": throttledCursors / ticks,
		"relay_owner_messages_per_s": ticks * (E - 1 + float64(w.Relays)),
		"relay_messages_per_s_each":  ticks * V / float64(w.Relays),
		"viewer_fetches_from_owner":  0,
		"note":                       "a viewer needs the text, not each op: the owner publishes one view per tick to a relay tier that viewers long-poll",
	}

	// Partitioning: one viral document among 40 ordinary ones on 4 nodes.
	p := collab.NewPlacement("n1", "n2", "n3", "n4")
	load := map[string]float64{"viral": 500}
	for i := 0; i < 40; i++ {
		load[fmt.Sprintf("doc%02d", i)] = 20
	}
	hot := p.Owner("viral")
	before := p.NodeLoads(load)
	moves := p.Rebalance(load, 0.1, 50)
	after := p.NodeLoads(load)
	var moved []string
	for _, m := range moves {
		moved = append(moved, fmt.Sprintf("%s %s->%s", m.Doc, m.From, m.To))
	}
	sort.Strings(moved)
	// Losing a node: rendezvous hashing moves only that node's documents.
	q := collab.NewPlacement("n1", "n2", "n3", "n4")
	own := map[string]string{}
	for d := range load {
		own[d] = q.Owner(d)
	}
	q.SetDown("n2", true)
	movedOnLoss, ownedByN2 := 0, 0
	for d, o := range own {
		if o == "n2" {
			ownedByN2++
		}
		if q.Owner(d) != o {
			movedOnLoss++
		}
	}
	part := map[string]any{"docs": len(load), "viral_on": hot, "loads_before": before, "moves": moved, "loads_after": after,
		"viral_moved": p.Owner("viral") != hot, "node_n2_lost_docs_it_owned": ownedByN2, "docs_moved_when_n2_lost": movedOnLoss}
	return map[string]any{"fan_out": fan, "partitioning": part}
}

// Command demo walks through every worked example of the lesson and prints
// what happens: OT transform and the divergence bug, the RGA CRDT and its
// garbage collection, sessions (presence, offline, undo, permissions),
// persistence and history, failover and partitions, and the viral
// document's fan-out.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples are the same code as the golden files in
// tests/regression/golden, so their output never changes. The demo checks
// the properties it prints and exits with status 1 if one does not hold.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"sort"
	"strings"

	"tutorials/system-design/full-systems/collaborative-editing/internal/scenarios"
)

var failed []string

func check(ok bool, what string) {
	if !ok {
		failed = append(failed, what)
		fmt.Println("   !! NOT AS EXPECTED:", what)
	}
}

// view turns a scenario result into generic JSON values for printing.
func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func m(v any) map[string]any { return v.(map[string]any) }

func list(v any) []map[string]any {
	var out []map[string]any
	for _, x := range v.([]any) {
		out = append(out, x.(map[string]any))
	}
	return out
}

func kv(v any) string {
	mm := m(v)
	keys := make([]string, 0, len(mm))
	for k := range mm {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var parts []string
	for _, k := range keys {
		parts = append(parts, fmt.Sprintf("%s %v", k, mm[k]))
	}
	return strings.Join(parts, ", ")
}

func header(n int, title string) { fmt.Printf("\n== %d. %s\n", n, title) }

func main() {
	ot()
	crdt()
	sessions()
	persistence()
	failover()
	scale()
	if len(failed) > 0 {
		fmt.Fprintf(os.Stderr, "demo failed: %s\n", strings.Join(failed, "; "))
		os.Exit(1)
	}
	fmt.Println("\nOK: every example behaved as described")
}

func ot() {
	g := view(scenarios.OTTransform())
	header(1, "OT with a central server: transform, TP1 and the divergence bug")
	for _, p := range list(g["pairs"]) {
		fmt.Printf("   %-38s doc %-8q alice %-12s bob %-12s -> alice sees %-8q bob sees %-8q\n", p["case"], p["doc"], p["alice_op"], p["bob_op"], p["alice_site"], p["bob_site"])
		check(p["converged"] == !strings.Contains(p["case"].(string), "broken"), fmt.Sprint(p["case"]))
	}
	good, bad := m(g["tp1_correct_transform"]), m(g["tp1_broken_transform"])
	fmt.Printf("   TP1 on %v random pairs: correct transform diverged %v times, broken one %v times (first: %v)\n",
		good["random_pairs"], good["diverged"], bad["diverged"], kv(bad["first_counterexample"]))
	check(good["diverged"] == 0.0 && bad["diverged"].(float64) > 0, "TP1 check")
	fmt.Println("   alice's client while one op is in flight:")
	for _, s := range list(g["client_state_machine"]) {
		sent := ""
		if s["sent"] != nil {
			sent = "  sends " + s["sent"].(string)
		}
		fmt.Printf("     %-42s %-22s %q%s\n", s["step"], s["state"], s["text"], sent)
	}
	r := m(g["random_editing_4_clients"])
	fmt.Printf("   4 clients, random delivery: %v of %v seeds converged (%v revisions, %v transforms)\n", r["converged_seeds"], r["seeds"], r["server_revisions"], r["transforms_total"])
	check(r["converged_seeds"] == r["seeds"], "OT random convergence")
}

func crdt() {
	g := view(scenarios.CRDTRGA())
	header(2, "RGA sequence CRDT: no central order")
	fmt.Printf("   x, y, z typed at once into \"ab\", every delivery order: %s\n", kv(m(g["three_concurrent_inserts_into_ab"])["delivery_orders"]))
	r := m(g["random_editing_5_replicas"])
	fmt.Printf("   5 replicas, random delivery with %v duplicates: %v of %v seeds converged (up to %v ops waited for a dependency)\n",
		r["duplicate_deliveries"], r["converged_seeds"], r["seeds"], r["max_buffered_ops_seen"])
	check(r["converged_seeds"] == r["seeds"], "CRDT random convergence")
	w := m(g["concurrent_words"])
	fmt.Printf("   4 words typed at the same spot at once: %v of %v seeds interleaved (seed 1: %q)\n", w["seeds_with_interleaving"], w["seeds"], w["seed_1_text"])
	check(w["seeds_with_interleaving"] == 0.0, "words intact")
	for _, k := range []string{"gc_safe_delivered", "gc_safe_in_flight", "gc_naive_delivered_diverges", "gc_naive_in_flight_gets_stuck"} {
		s := m(g[k])
		fmt.Printf("   %-30s purged %v at alice -> %s; stuck %v; converged %v\n", k, s["tombstones_purged_at_alice"], kv(s["final_texts"]), s["ops_stuck_in_alices_buffer"], s["converged"])
		check(s["converged"] == strings.HasPrefix(k, "gc_safe"), k)
	}
	md := m(g["metadata_2000_chars"])
	fp := m(md["footprint"])
	fmt.Printf("   2,000 chars with %v tombstones: %v B/char naive encoding, %v B/char run-length, %v B in memory (%v B per element)\n",
		fp["tombstones"], md["naive_bytes_per_visible_char"], md["run_bytes_per_visible_char"], md["in_memory_bytes"], md["in_memory_bytes_per_element"])
}

func sessions() {
	g := view(scenarios.SessionsOfflineUndo())
	header(3, "Sessions: presence, offline, undo, permissions")
	p := m(g["presence"])
	fmt.Printf("   presence: %v cursor moves -> %v broadcasts (%v coalesced); messages to other editors %v -> %v\n",
		p["moves_received"], p["cursor_updates_sent"], p["coalesced"], p["messages_to_other_editors_unthrottled"], p["messages_to_other_editors_throttled"])
	for _, k := range []string{"offline_short", "offline_past_compaction"} {
		o := m(g[k])
		fmt.Printf("   %s: %v keystrokes offline vs %v remote ops: resend %v; %s; converged %v\n", k, o["alice_keystrokes_offline"], o["bob_ops_meanwhile"], o["resend_of_first_op"], o["recovery"], o["converged"])
		check(o["converged"] == true && o["alice_text_intact"] == true, k)
	}
	fmt.Println("   undo is per user:")
	for _, s := range list(g["undo_per_user"]) {
		fmt.Printf("     %-30s %q\n", s["step"], s["text"])
	}
	for _, r := range list(g["permissions"]) {
		fmt.Printf("   %-40s carol edits %s, carol comments %s, dave edits %s, bob after downgrade %s\n", r["mode"], r["carol_commenter_edits"], r["carol_comments"], r["dave_viewer_edits"], r["bob_after_downgrade_to_viewer"])
		check((r["bob_after_downgrade_to_viewer"] == "ok") == strings.Contains(r["mode"].(string), "bug"), "permissions "+r["mode"].(string))
	}
}

func persistence() {
	g := view(scenarios.PersistenceHistory())
	header(4, "Persistence: op log, snapshots, compaction, history, restore")
	s := m(g["storage"])
	fmt.Printf("   %v ops: %v log bytes (%v B per entry), snapshots every %v, log kept %v entries; load = %v\n",
		s["ops"], s["log_bytes_written"], s["avg_entry_bytes"], s["snapshot_every"], s["log_entries_kept"], s["load_reads"])
	for _, h := range list(g["version_history"]) {
		fmt.Printf("     text at rev %-5v %v\n", h["rev"], h["result"])
	}
	r := m(g["restore"])
	fmt.Printf("   restore rev %v becomes rev %v; bob's concurrent edit lands as rev %v; result = rev 300 + bob's edit: %v\n", r["restored_to"], r["restore_is_new_revision"], r["bob_op_landed_as"], r["text_is_rev_300_plus_bobs_edit"])
	check(r["text_is_rev_300_plus_bobs_edit"] == true, "restore")
	c := m(g["comments"])
	fmt.Printf("   comment on %q at %v -> %q at %v after edits (and %v after moving the doc)\n", c["anchored_word"], c["comment_pos"], c["anchored_word_after"], c["pos_after_edits"], c["pos_after_move_to_n2"])
	check(c["anchored_word"] == c["anchored_word_after"], "comment anchor")
}

func failover() {
	g := view(scenarios.FailoverPartition())
	header(5, "Failover, fencing and partitions")
	s := m(g["log_before_ack"])
	fmt.Printf("   log before ack: crash of %v after %v acks -> retry after %vs, %v takes over (epoch %v) at rev %v; resend of op 10: duplicate %v\n",
		s["crashed"], s["acked_ops"], s["first_retry_after_s"], s["new_owner"], s["new_epoch"], s["rev_after_failover"], m(s["resend_of_op_10"])["duplicate"])
	check(s["rev_after_failover"] == 10.0, "failover keeps acked ops")
	b := m(g["ack_before_log_bug"])
	fmt.Printf("   ack before log (bug): %v acked, %v lost, server back at rev %v, a client at rev 7 gets %v\n", b["acked_ops"], b["lost_acked_ops"], b["rev_after_failover"], b["client_that_saw_rev_7_sends"])
	check(b["lost_acked_ops"] == 3.0, "ack before log loses ops")
	for _, k := range []string{"fenced_stale_owner", "unfenced_stale_owner_bug"} {
		f := m(g[k])
		fmt.Printf("   %-26s stale write %v, log revisions %v, next load %v\n", k, f["stale_write"], f["log_revisions"], f["next_load"])
	}
	for _, p := range list(g["partitions"]) {
		fmt.Printf("   %s:\n", p["case"])
		if p["during"] != nil {
			fmt.Printf("     during: %s\n     after heal: %q (converged %v)\n", kv(p["during"]), p["after_heal"], p["converged"])
			check(p["converged"] == true, fmt.Sprint(p["case"]))
		} else {
			fmt.Printf("     log unreachable: %v; after the lease TTL the old owner says %q; new owner %v: %v\n",
				p["write_while_log_unreachable"], p["write_after_lease_ttl_on_old_owner"], p["new_owner"], p["write_on_new_owner_after_ttl"])
		}
	}
}

func scale() {
	g := view(scenarios.ScaleViralDoc())
	header(6, "The viral document: fan-out and partitioning")
	f := m(g["fan_out"])
	fmt.Printf("   500 editors + 10,000 viewers: every op and cursor to everyone %.0f msgs/s; batched per 50 ms tick %.0f; with a viewer relay the owner sends %.0f\n",
		f["naive_messages_per_s"], f["batched_messages_per_s"], f["relay_owner_messages_per_s"])
	p := m(g["partitioning"])
	fmt.Printf("   41 docs on 4 nodes: loads %s -> %s after %d moves (viral doc moved: %v); losing n2 moves %v docs, all of them n2's\n",
		kv(p["loads_before"]), kv(p["loads_after"]), len(p["moves"].([]any)), p["viral_moved"], p["docs_moved_when_n2_lost"])
	check(p["viral_moved"] == false && p["docs_moved_when_n2_lost"] == p["node_n2_lost_docs_it_owned"], "partitioning")
}

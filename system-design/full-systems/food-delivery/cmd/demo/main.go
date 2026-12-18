// Command demo walks through every worked example of the lesson and prints
// what happens, checking each claim the README makes about it, then runs a
// small end-to-end HTTP session (customers, tablets, riders) on loopback.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples run on a virtual clock and are the same scripts as the
// golden files in tests/regression/golden, so the output never changes. The
// demo exits with status 1 if any check fails.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"

	"tutorials/system-design/full-systems/food-delivery/internal/scenarios"
	"tutorials/system-design/full-systems/food-delivery/internal/sim"
)

var failed []string

func check(ok bool, what string) {
	mark := "ok  "
	if !ok {
		mark = "FAIL"
		failed = append(failed, what)
	}
	fmt.Printf("   [%s] %s\n", mark, what)
}

func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func m(v any, path ...string) any {
	for _, p := range path {
		v = v.(map[string]any)[p]
	}
	return v
}

func f(v any, path ...string) float64 { return m(v, path...).(float64) }

func header(n int, title string) { fmt.Printf("\n== %d. %s\n", n, title) }

func main() {
	g := view(scenarios.ExampleScenarios())

	s := g["search_and_menu"]
	header(1, "search near Koramangala at 19:00, and the menu cache")
	for _, r := range m(s, "query_biryani", "results").([]any) {
		r := r.(map[string]any)
		fmt.Printf("   %-22s %4.2f km  rating %.1f  eta %4.1f min  matched %v\n", r["name"], r["distance_km"], r["rating"], r["eta_minutes"], r["matched_dishes"])
	}
	st := m(s, "query_biryani", "stats")
	fmt.Printf("   stats: %v\n", st)
	for _, r := range m(s, "menu_cache_reads").([]any) {
		r := r.(map[string]any)
		fmt.Printf("   %s %-40s %-6s served %-8s database loads %v\n", r["at"], r["read"], r["outcome"], r["served"], r["database_loads"])
	}
	check(f(st, "out_of_radius") == 1 && f(st, "closed") == 1, "the far biryani house is out of radius and the bakery is closed")
	check(f(s, "coalescing", "coalesced") == 49, "50 readers of a cold menu cause one database load")
	check(f(s, "hot_key_one_node", "answered_from_l1") > 0, "a hot restaurant is answered from the node's own memory")

	c := g["cart_pricing"]
	header(2, "cart pricing (paise)")
	for _, k := range []string{"near_no_surge", "far_with_surge", "with_welcome50", "coupon_below_minimum"} {
		q := m(c, k)
		fmt.Printf("   %-22s subtotal %6.0f packaging %4.0f food tax %5.0f distance %4.2f km surge %.1f fee %5.0f fee tax %4.0f discount %6.0f total %6.0f %v\n",
			k, f(q, "subtotal_paise"), f(q, "packaging_paise"), f(q, "food_tax_paise"), f(q, "distance_km"), f(q, "surge"), f(q, "delivery_fee_paise"),
			f(q, "delivery_tax_paise"), f(q, "discount_paise"), f(q, "total_paise"), q.(map[string]any)["coupon_error"])
	}
	check(f(c, "with_welcome50", "discount_paise") == 10000, "WELCOME50 is capped at Rs 100")

	o := g["order_saga"]
	header(3, "the order saga and its compensations")
	for _, l := range m(o, "timeline").([]any) {
		fmt.Println("   " + l.(string))
	}
	check(m(o, "captured_minus_refunded_equals_delivered").(bool), "captured minus refunded equals the delivered orders")
	check(f(o, "gateway", "orders_charged_twice") == 0, "no order charged twice")
	check(m(o, "duplicate_post_of_a", "same_order").(bool), "a duplicate POST returns the first order")
	check(f(o, "thali_portions", "at_the_end") == 2, "the declined order gave its two thalis back")

	r := g["consistency_races"]
	header(4, "consistency races")
	fmt.Printf("   coupon check-then-act: limit 3, %v redemptions; atomic: %v\n", m(r, "coupon_check_then_act", "redemptions"), m(r, "coupon_atomic", "outcomes"))
	fmt.Printf("   last portion check-then-act: sold %v of 1; atomic: first %v, second %v\n", m(r, "last_portion_check_then_act", "sold"),
		m(r, "last_portion_atomic", "first"), m(r, "last_portion_atomic", "second"))
	fmt.Printf("   payment retry with a new key: %v charges; with the order's key: %v\n", m(r, "payment_new_key_per_try", "charges"), m(r, "payment_order_key", "charges"))
	check(f(r, "coupon_check_then_act", "redemptions") == 5 && f(r, "coupon_atomic", "used") == 3, "the naive coupon overshoots, the atomic one stops at its limit")
	check(f(r, "coupon_atomic_500_goroutines", "succeeded") == 100, "500 concurrent redemptions of a 100-use coupon: exactly 100 succeed")
	check(f(r, "last_portion_check_then_act", "sold") == 2 && m(r, "last_portion_atomic", "second") == "sold out", "the last portion sells twice only in the naive version")
	check(f(r, "payment_order_key", "charges") == 1, "retrying with the order's key charges once")

	d := g["dispatch_batching"]
	header(5, "dispatch: greedy against batched, and stacking")
	fmt.Printf("   greedy  %v total %v\n", m(d, "greedy", "assignments"), m(d, "greedy", "total_cost"))
	fmt.Printf("   batched %v total %v\n", m(d, "batched", "assignments"), m(d, "batched", "total_cost"))
	fmt.Printf("   stacking: %v\n", m(d, "stacking"))
	check(f(d, "batched", "total_cost") < f(d, "greedy", "total_cost"), "the batched assignment costs less than greedy")

	e := g["eta_and_tracking"]
	header(6, "ETA learning, calibration and tracking")
	fmt.Printf("   promise with the declared prep time %v min, with the learned one %v min\n", m(e, "promise", "promise_declared_min"), m(e, "promise", "promise_learned_min"))
	fmt.Printf("   within 5 minutes: declared %v%%, learned %v%%\n", m(e, "calibration_declared", "within_5_minutes_pct"), m(e, "calibration_learned", "within_5_minutes_pct"))
	for _, l := range m(e, "rate_limit_0_2_per_s_burst_2").([]any) {
		fmt.Println("   " + l.(string))
	}
	check(f(e, "calibration_learned", "within_5_minutes_pct") > f(e, "calibration_declared", "within_5_minutes_pct"), "learning the kitchen's time makes promises keepable")
	check(m(e, "long_poll", "woke_on_change").(bool), "a long-poll wakes when the order changes")

	fl := g["failure_drills"]
	header(7, "failure drills")
	fmt.Printf("   gateway slow: after 10 s %v; after recovery %v\n", m(fl, "payment_gateway_slow", "after_10_seconds"), m(fl, "payment_gateway_slow", "after_recovery"))
	fmt.Printf("   tablet offline: %v\n", m(fl, "restaurant_tablet_offline", "history"))
	fmt.Printf("   rider offline before pickup: %v\n", m(fl, "rider_offline_before_pickup", "timeline"))
	fmt.Printf("   rider offline after pickup: %v\n", m(fl, "rider_offline_after_pickup", "timeline"))
	fmt.Printf("   region outage: blr while down %q, failed over %v, after %q\n", m(fl, "region_outage", "blr_while_down"), m(fl, "region_outage", "failed_over"),
		m(fl, "region_outage", "blr_after_failover"))
	fmt.Printf("   outbox relay crash: %v\n", m(fl, "outbox_relay_crash"))
	check(f(fl, "payment_gateway_slow", "after_recovery", "captured") == 8 && f(fl, "payment_gateway_slow", "gateway", "orders_charged_twice") == 0,
		"every order paid once after the gateway recovered")
	check(m(fl, "restaurant_tablet_offline", "at_t+3m30s", "state") == "refunded", "an unanswered order is auto-rejected and refunded")
	check(strings.Contains(fmt.Sprint(m(fl, "rider_offline_before_pickup", "timeline")), "reassigned to"), "a silent rider's order is reassigned")
	check(m(fl, "rider_offline_after_pickup", "gateway", "refunded_paise") == m(fl, "rider_offline_after_pickup", "gateway", "captured_paise"),
		"food lost with a silent rider is refunded in full")
	check(m(fl, "region_outage", "blr_after_failover") == "ok", "Bengaluru serves from its standby region after failover")
	check(f(fl, "outbox_relay_crash", "notifications_sent") == 4, "a relay crash re-sends events but each notification goes out once")

	header(8, "end to end over HTTP on loopback (8 clients, 300 orders)")
	res, err := sim.RunHTTP(8, 300)
	check(err == nil, "the HTTP session ran")
	fmt.Printf("   %d requests; orders created %d; final states %v; rate limited %d\n", res.Requests, res.Created, res.Final, res.RateLimited)
	if err := res.Check(); err != nil {
		check(false, err.Error())
	} else {
		check(true, "every order ended in a terminal state, nobody was charged twice, coupons and portions add up")
	}

	if len(failed) > 0 {
		fmt.Fprintf(os.Stderr, "\ndemo failed: %d check(s): %s\n", len(failed), strings.Join(failed, "; "))
		os.Exit(1)
	}
	fmt.Println("\nOK: every example ran and every check passed")
}

// Text tables for the dinner-rush simulation, printed by make load-test.
//
// Author: Animesh Kumar Dubey

package sim

import "fmt"

// RushTable formats the dinner-rush results side by side.
func RushTable(rs []RushResult) string {
	out := fmt.Sprintf("%-36s %6s %8s %8s %8s %8s %8s %8s %8s %7s %7s %7s %6s %7s %7s\n",
		"dispatch", "riders", "assign", "assign", "accept", "accept", "deliver", "deliver", "rider", "food", "stacked", "util", "ETA", "ETA", "stuck")
	out += fmt.Sprintf("%-36s %6s %8s %8s %8s %8s %8s %8s %8s %7s %7s %7s %6s %7s %7s\n",
		"", "", "p50 s", "p99 s", "p50 s", "p99 s", "p50 min", "p95 min", "wait min", "wait", "%", "%", "bias", "<=5m %", "")
	for _, r := range rs {
		out += fmt.Sprintf("%-36s %6d %8.1f %8.1f %8.1f %8.1f %8.1f %8.1f %8.2f %7.2f %7.1f %7.1f %6.2f %7.1f %7d\n",
			r.Name, r.Riders, r.AssignP50s, r.AssignP99s, r.SinceAcceptP50s, r.SinceAcceptP99s, r.DeliveryP50m, r.DeliveryP95m, r.RiderIdleAtRestMin, r.FoodWaitMin,
			r.StackedPct, r.UtilisationPct, r.ETA.BiasMin, r.ETA.Within5Pct, r.Stuck)
	}
	for _, r := range rs {
		out += fmt.Sprintf("  %s: placed %d, delivered %d, refunded %d, cancelled before charge %d; charged twice %d, coupon over limit %d, oversold %d, money balanced %v\n",
			r.Name, r.Placed, r.Delivered, r.Refunded, r.CancelledNoCharge, r.DoubleCharged, r.CouponOveruse, r.Oversold, r.MoneyBalanced)
	}
	return out
}

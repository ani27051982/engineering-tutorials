// The tables of the README, the demo and the load test. They are written
// from the results, and a regression test looks for each of them in
// README.md, so no number there is typed in by hand.
//
// Author: Animesh Kumar Dubey

package scenarios

import (
	"fmt"
	"strconv"
	"strings"
)

func table(head []string, rows [][]string) string {
	var b strings.Builder
	line := func(cells []string) { b.WriteString("| " + strings.Join(cells, " | ") + " |\n") }
	line(head)
	b.WriteString("|" + strings.Repeat("---|", len(head)) + "\n")
	for _, r := range rows {
		line(r)
	}
	return b.String()
}

// count writes a whole number with thousands separators.
func count(n int) string {
	s := strconv.Itoa(n)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	return s
}

func num(x float64) string {
	if x >= 1000 {
		return count(int(x))
	}
	return strconv.FormatFloat(x, 'f', -1, 64)
}

func pct(x float64) string  { return num(x) + "%" }
func msec(x float64) string { return num(x) + " ms" }

// Sections shows the requests and what became of them.
func (r OneRequest) Sections() []Section {
	var rows [][]string
	for _, c := range r.Calls {
		seen := "nothing"
		for _, s := range c.Seen {
			seen = fmt.Sprintf("%s, as %s, epoch %s", s.Cell, s.Customer, s.Epoch)
		}
		rows = append(rows, []string{c.What, strconv.Itoa(c.Status), "`" + c.Answer + "`", seen})
	}
	return []Section{{"1. One request through the router", table([]string{"acme sends", "Status", "Answer", "What the router passed on"}, rows)}}
}

// Sections shows who was hit.
func (b BlastRadius) Sections() []Section {
	var rows [][]string
	for _, r := range b.Rows {
		others := "no others"
		if r.OthersP99 > 0 {
			others = msec(r.OthersP99)
		}
		rows = append(rows, []string{r.Incident, fmt.Sprintf("%d x %d", r.Cells, r.Servers), pct(r.HitPct), count(r.Failed), msec(r.WorstP99), others})
	}
	return []Section{{"2. The blast radius", table([]string{"Incident", "Cells x servers", "Customers hit", "Failed requests", "p99 in that cell", "p99 elsewhere"}, rows)}}
}

// Sections shows the load curve, the limits and the plans.
func (c CellSize) Sections() []Section {
	var points, limits, plans [][]string
	for _, p := range c.Points {
		points = append(points, []string{num(p.Rate), num(p.Done), msec(p.P50), msec(p.P99), pct(p.FailedPct), pct(p.DBBusyPct)})
	}
	for _, l := range c.Limits {
		limits = append(limits, []string{l.Situation, num(l.Rate) + "/s"})
	}
	for _, p := range c.Plans {
		plans = append(plans, []string{num(p.CellRate) + "/s", count(p.Cells), count(p.Servers), count(p.Fixed), count(p.Total), "+" + pct(p.ExtraPct), pct(p.HitPct)})
	}
	return []Section{
		{"3a. One cell under growing load", table([]string{"Requests/s", "Answered/s", "p50", "p99", "Failed", "Database busy"}, points)},
		{"3b. The largest load with a p99 of at most " + msec(c.GoalMs), table([]string{"Situation", "Largest load"}, limits)},
		{"3c. " + num(c.Total) + " requests/s with cells of different sizes", table([]string{"Cell size", "Cells", "Servers", "Fixed machines", "Machines in all", "More than the largest", "Customers hit by one cell"}, plans)},
	}
}

// Sections shows the timeline and the wrong ways.
func (m MoveExample) Sections() []Section {
	var line, ways [][]string
	for _, t := range m.Timeline {
		gap := ""
		if strings.HasPrefix(t.What, "2. follow: next") {
			gap = count(t.Gap)
		}
		line = append(line, []string{msec(t.AtMs), t.What, count(t.Copied), gap, count(t.Acked)})
	}
	for _, w := range m.Ways {
		pause := msec(w.PauseMs)
		if w.TwoOwners > 0 {
			pause = "none"
		}
		ways = append(ways, []string{w.Way, count(w.Acked), count(w.Lost), count(w.Doubled), count(w.Unconfirmed), count(w.TwoOwners), pause})
	}
	return []Section{
		{"4a. Moving a busy customer", table([]string{"Time", "Step", "Rows copied", "Gap", "Orders acknowledged meanwhile"}, line)},
		{"4b. The pause", table([]string{"", "Time"}, [][]string{{"from the fence to the open target", msec(m.PauseMs)}, {"slowest order of the customer before the move", msec(m.UsualMs)},
			{"slowest order of the customer during the move", msec(m.SlowestMs)}, {"slowest order of the neighbour in the same cell", msec(m.NeighborMs)}})},
		{"4c. Four steps and four shortcuts", table([]string{"Way", "Orders acknowledged", "Lost", "Doubled", "Never confirmed", "Moments with two owners", "Pause"}, ways)},
	}
}

// Sections shows the deaths of the mover. Deaths in the same state that end
// in the same way share a line.
func (m MoverCrash) Sections() []Section {
	var rows [][]string
	for i := 0; i < len(m.Rows); {
		line, calls := m.Rows[i], []string{}
		waits := line.PauseMs > m.LeaseMs/2
		for ; i < len(m.Rows); i++ {
			r := m.Rows[i]
			if r.State != line.State || r.Outcome != line.Outcome || (r.PauseMs > m.LeaseMs/2) != waits {
				break
			}
			call := strings.Fields(r.Call)[0]
			if !strings.Contains(strings.Join(calls, ", "), call) {
				calls = append(calls, call)
			}
			line.PauseMs = max(line.PauseMs, r.PauseMs)
			line.Lost, line.Doubled, line.Refused = max(line.Lost, r.Lost), max(line.Doubled, r.Doubled), max(line.Refused, r.Refused)
		}
		rows = append(rows, []string{line.State, strings.Join(calls, ", "), line.Outcome, line.Cell, msec(line.PauseMs), count(line.Lost), count(line.Doubled), count(line.Refused)})
	}
	return []Section{{"5. The mover dies after each call", table([]string{"Journal says", "Died after a call to", "The next mover", "Customer is in", "Longest wait of an order", "Lost", "Doubled", "Refused"}, rows)}}
}

// Sections shows the releases and the bake times.
func (r ReleaseExample) Sections() []Section {
	var rows, bakes [][]string
	for _, x := range r.Rows {
		rows = append(rows, []string{x.Release, count(x.Cells), x.How, num(x.FoundMin) + " min", count(x.CellsWith), pct(x.HitPct), count(x.Minutes)})
	}
	for _, b := range r.Bakes {
		bakes = append(bakes, []string{num(b.BakeMin) + " min", num(b.GoodHours) + " h", pct(b.LateHit), count(b.ClockHave), pct(b.ClockHit)})
	}
	return []Section{
		{"6a. Three bad releases", table([]string{"Release", "Cells", "How", "Taken back after", "Cells that got it", "Customers hit", "Customer-minutes with errors"}, rows)},
		{"6b. How long to wait, with 10 cells", table([]string{"Bake time", "A good release is everywhere after", "Hit by one that fails 20 minutes after it arrives", "Cells that have one with a bug at a fixed time, 22 minutes after the start", "Customers hit by that"}, bakes)},
	}
}

// Sections shows the diary of the outage.
func (m MapStoreDown) Sections() []Section {
	var rows [][]string
	for _, r := range m.Rows {
		rows = append(rows, []string{strconv.Itoa(r.Minute), r.Event, count(r.Orders), count(r.Refused), fmt.Sprintf("%d, %s", r.Version, r.Source), r.Note})
	}
	return []Section{{"7. The map store is gone", table([]string{"Minute", "What happens", "Orders since the last line", "Refused", "Router 1: map version, from", "Result"}, rows)}}
}

// Sections shows the plan, one column per level.
func (c Capacity) Sections() []Section {
	head := []string{""}
	names := []string{"Customers", "Peak requests/s", "Cells", "Servers in the cells", "Other machines in the cells", "Routers", "Map in each router", "Customers hit by one cell", "A release takes"}
	rows := make([][]string, len(names))
	for i, n := range names {
		rows[i] = []string{n}
	}
	for _, p := range c.Plans {
		head = append(head, p.Level)
		for i, v := range []string{count(p.Customers), num(p.Rate), count(p.Cells), count(p.Servers), count(p.Machines), count(p.Routers), num(p.MapMB) + " MB", pct(p.HitPct), num(p.ReleaseH) + " h"} {
			rows[i] = append(rows[i], v)
		}
	}
	return []Section{{"Capacity plan", table(head, rows)}}
}

// Sections shows the day.
func (d Days) Sections() []Section {
	var all, who [][]string
	for _, r := range d.Rows {
		all = append(all, []string{count(r.Cells), count(r.Servers), count(r.Requests), count(r.Failed), pct(r.FailedPct), pct(r.HitPct), msec(r.P50), msec(r.P95), msec(r.P99)})
		who = append(who, []string{count(r.Cells), count(r.ByRelease), count(r.ByCrash), count(r.ByDatabase), num(r.ReleaseMin) + " min"})
	}
	return []Section{
		{"Load: one day", table([]string{"Cells", "Servers", "Requests", "Failed", "Failed share", "Customers with a failure", "p50", "p95", "p99"}, all)},
		{"Load: customers hit by each incident", table([]string{"Cells", "Bad release at 9:00", "Crashing request at 13:00", "Database failure at 17:00", "Release taken back after"}, who)},
	}
}

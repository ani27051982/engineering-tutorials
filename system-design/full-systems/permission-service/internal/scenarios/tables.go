// The tables of the README, the demo and the load test. They are written
// from the results, and a regression test looks for each of them in
// README.md, so no number there is typed in by hand.
//
// Author: Animesh Kumar Dubey

package scenarios

import (
	"fmt"
	"io"
	"strconv"
	"strings"

	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

// table writes a Markdown table.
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
func count[T int | int64](n T) string {
	s := strconv.FormatInt(int64(n), 10)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	return s
}

func num(x float64) string { return strconv.FormatFloat(x, 'f', -1, 64) }

// Table shows each question with its answer and its work.
func (o OneCheck) Table() string {
	var rows [][]string
	for _, c := range o.Checks {
		answer := "denied"
		if c.Allowed {
			answer = "allowed"
		}
		rows = append(rows, []string{"`" + c.Question + "`", c.Note, answer, c.Source, fmt.Sprint(c.Work.Trips), fmt.Sprint(c.Work.Reads)})
	}
	return table([]string{"Question", "Note", "Answer", "From", "Round trips", "Tuple queries"}, rows)
}

// Reasons shows why the n-th question got its answer.
func (o OneCheck) Reasons(n int) string {
	return o.Checks[n].Question + "\n  " + strings.Join(o.Checks[n].Why, "\n  ") + "\n"
}

// Table shows, for every variant, region and moment, whether Bob got in.
func (e Enemy) Table() string {
	head := []string{"Service", "Seconds after the removal"}
	var rows [][]string
	for i := 0; i < len(e.Tries); i += 3 {
		x := e.Tries[i]
		row := []string{x.Version, num(x.AtS)}
		for _, y := range e.Tries[i : i+3] {
			if i == 0 {
				head = append(head, y.Region)
			}
			cell := "kept out"
			if y.Allowed {
				cell = "**let in**"
			}
			row = append(row, cell)
		}
		rows = append(rows, row)
	}
	return table(head, rows)
}

// Table shows the price and the gain of each rounding step.
func (r Rounding) Table() string {
	var rows [][]string
	for _, x := range r.Rows {
		name := num(x.RoundingS) + " s"
		if x.RoundingS == 0 {
			name = "exact"
		}
		rows = append(rows, []string{name, num(x.HitPct) + "%", count(x.Reads), num(x.ReadsPerCheck),
			num(x.MeanDelayS) + " s", num(x.MaxDelayS) + " s", fmt.Sprintf("%d of %d", x.LetInWithout, x.Removed), fmt.Sprintf("%d of %d", x.LetInToken, x.Removed)})
	}
	return table([]string{"Rounding", "Cache hits", "Store reads", "Reads per check", "Removal seen after (mean)", "(longest)",
		"Let in right after, no token", "Let in right after, token"}, rows)
}

// Table compares walking and asking the index.
func (g Groups) Table() string {
	var rows [][]string
	for _, x := range g.Rows {
		rows = append(rows, []string{x.Shape, count(x.WalkReads), count(x.WalkTrips), num(x.WalkMs) + " ms", num(x.IndexMs) + " ms",
			count(x.Nested), count(x.JoinCost), count(x.AttachCost)})
	}
	return table([]string{"Groups", "Walk: queries", "Walk: round trips", "Walk: time", "Index: time", "Index entries for nesting",
		"Entries touched: a person joins", "Entries touched: the top group is put into another"}, rows)
}

// Table shows who answered while the index was away.
func (l IndexLag) Table() string {
	var rows [][]string
	for _, x := range l.Rows {
		rows = append(rows, []string{num(x.AtS), x.Event, count(x.Head), count(x.Index), count(x.ByIndex), count(x.ByWalk), count(x.Wrong)})
	}
	return table([]string{"Second", "Event", "Newest version", "Index at", "By the index", "By a walk", "Wrong"}, rows)
}

// Table shows the store reads of 1,000 checks at once.
func (h HotGroup) Table() string {
	var rows [][]string
	for _, x := range h.Rows {
		rows = append(rows, []string{x.Users, x.Mode, count(x.Reads), count(x.Joined), count(x.Yes)})
	}
	return table([]string{"Asked for", "Service", "Store reads", "Queries that waited for another read", "Allowed"}, rows)
}

// Table shows the outage second by second.
func (o Outage) Table() string {
	var rows [][]string
	for _, x := range o.Rows {
		rows = append(rows, []string{count(x.Second), x.Event, x.Breaker, count(x.Tried), count(x.Fresh), count(x.Cached), count(x.Refused), count(x.Wrong), count(x.SlowestMs) + " ms"})
	}
	return table([]string{"Second", "Event", "Breaker", "Calls to the store", "Answered with the store", "Answered from cache", "Refused", "Wrong", "Slowest"}, rows)
}

// Table compares the hedging policies.
func (h Hedging) Table() string {
	var rows [][]string
	for _, x := range h.Rows {
		rows = append(rows, []string{x.Policy, num(x.P50Ms) + " ms", num(x.P99Ms) + " ms", num(x.P999Ms) + " ms", num(x.ExtraPct) + "%"})
	}
	return table([]string{"Second request", "p50", "p99", "p99.9", "Extra reads"}, rows)
}

// Table shows the plan, one column per level.
func (c Capacity) Table() string {
	head := []string{""}
	rows := [][]string{{"Peak checks/s"}, {"Stored tuples"}, {"Writes/s"}, {"Tuple queries/s that reach the stores"}, {"Check servers, all regions"}, {"Replicas per region"},
		{"Size of one copy of the store"}, {"Answer cache per region"}, {"Group index per region"}, {"Change log, 5 minutes"}}
	for _, r := range c.Rows {
		head = append(head, r.Name)
		for i, v := range []string{count(r.Checks), count(r.Tuples), count(r.Writes), count(r.QueriesPerSec), count(r.CheckServers), count(r.Replicas),
			num(r.StoreGB) + " GB", num(r.CacheGB) + " GB", num(r.IndexGB) + " GB", num(r.LogMB) + " MB"} {
			rows[i] = append(rows[i], v)
		}
	}
	return table(head, rows)
}

// Speed shows time and store load of the four variants.
func (l Load) Speed() string {
	var rows [][]string
	for _, x := range l.Results {
		rows = append(rows, []string{x.Name, num(x.P50Ms) + " ms", num(x.P95Ms) + " ms", num(x.P99Ms) + " ms", num(sim.Round(x.ReadsPerCheck, 1)),
			num(x.HitPct) + "%", count(x.HandedOver)})
	}
	return table([]string{"Service", "p50", "p95", "p99", "Store reads per check", "Cache hits", "Handed to the main region"}, rows)
}

// Correctness shows the wrong answers of the four variants.
func (l Load) Correctness() string {
	var rows [][]string
	for _, x := range l.Results {
		rows = append(rows, []string{x.Name, count(x.Checks), count(x.Allowed), count(x.Denied), count(x.Refused), "**" + count(x.WrongAllowed) + "**", count(x.WrongDenied),
			fmt.Sprintf("%d of %d", x.LeaverLetIn, x.LeaverVisits)})
	}
	return table([]string{"Service", "Checks", "Allowed", "Denied", "Refused", "Wrongly allowed", "Wrongly denied", "Removed people let in"}, rows)
}

// Section is one table with a title.
type Section struct{ Title, Text string }

// Sections returns the tables of a result that Run has returned.
func Sections(result any) []Section {
	switch r := result.(type) {
	case OneCheck:
		return []Section{{"1. One check, step by step", r.Table()}, {"Why Bob may", r.Reasons(1)}, {"Why Carol may not", r.Reasons(3)}}
	case NewEnemy:
		return []Section{{"2a. Removed from the document, then new content", r.OldPermission.Table()},
			{"2b. Removed from the folder, then a document is moved in", r.MixedVersions.Table()}}
	case Rounding:
		return []Section{{"3. Rounded versions", r.Table()}}
	case Groups:
		return []Section{{"4. Deep and wide groups", r.Table()}}
	case IndexLag:
		return []Section{{"5. The index falls behind", r.Table()}}
	case HotGroup:
		return []Section{{"6. One group gets very busy", r.Table()}}
	case Outage:
		return []Section{{"7. The store stops answering", r.Table()}}
	case Hedging:
		return []Section{{"8. A second request for slow reads", r.Table()}}
	case Capacity:
		return []Section{{"Capacity plan", r.Table()}}
	case Load:
		return []Section{{"Load: speed", r.Speed()}, {"Load: right and wrong", r.Correctness()}}
	}
	return nil
}

// Check returns what is wrong with a result, in words. The claims are the
// ones that the README makes.
func Check(result any) []string {
	var bad []string
	claim := func(ok bool, text string) {
		if !ok {
			bad = append(bad, text)
		}
	}
	switch r := result.(type) {
	case OneCheck:
		claim(r.Checks[1].Allowed && !r.Checks[3].Allowed && !r.Checks[5].Allowed, "Bob may, Carol and Dave may not")
		claim(r.Checks[2].Source == "cache", "the second time the answer comes from the cache")
	case NewEnemy:
		for _, e := range []Enemy{r.OldPermission, r.MixedVersions} {
			last := e.Tries[len(e.Tries)-1].Version
			for _, x := range e.Tries {
				claim(x.Version != last || !x.Allowed, "with the token Bob is refused in "+x.Region)
			}
		}
		claim(len(r.OldPermission.WrongFor) == 2 && len(r.MixedVersions.WrongFor) == 1, "without the protection Bob gets in")
	case Rounding:
		for _, x := range r.Rows {
			claim(x.LetInToken == 0, "a token stops a removed person at once")
			claim(x.MaxDelayS <= x.RoundingS+1.05, "the delay is at most the rounding plus the lag")
		}
	case Groups:
		for _, x := range r.Rows {
			claim(x.WalkReads == 2*x.Groups, "the walk looks at every group once")
		}
	case IndexLag:
		for _, x := range r.Rows {
			claim(x.Wrong == 0, "the index never gives an answer for a version it does not have")
		}
		claim(r.BugWrong > 0, "an index that ignores versions is wrong")
	case HotGroup:
		for _, x := range r.Rows {
			claim(x.Yes == 1000 || x.Yes == 500, "sharing reads does not change answers")
		}
	case Outage:
		for _, x := range r.Rows {
			claim(x.Wrong == 0, "no wrong answer during the outage")
		}
	case Hedging:
		claim(r.Rows[1].P99Ms < r.Rows[0].P99Ms, "the second request cuts the p99")
	case Capacity:
		claim(r.Rows[2].Checks == 100*r.Rows[0].Checks, "the plan covers 1x to 100x")
	case Load:
		for i, x := range r.Results {
			claim(x.NotAtVersion == 0, x.Name+": every answer is right for its version")
			claim(i == 3 || x.WrongAllowed+x.WrongDenied == 0, x.Name+": no wrong answer with tokens")
			claim(i != 3 || x.WrongAllowed > 0, x.Name+": removed people get in")
		}
	}
	return bad
}

// Report writes the tables of a result and what is wrong with it, and
// returns how many claims do not hold.
func Report(w io.Writer, name string, result any) (failed int) {
	for _, s := range Sections(result) {
		fmt.Fprintf(w, "== %s ==\n\n%s\n", s.Title, s.Text)
	}
	bad := Check(result)
	for _, b := range bad {
		fmt.Fprintln(w, "FAIL:", b)
	}
	if len(bad) == 0 {
		fmt.Fprintf(w, "ok: %s\n\n", name)
	}
	return len(bad)
}

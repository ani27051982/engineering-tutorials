// Package scenarios holds the worked examples. cmd/golden writes their
// results to tests/regression/golden, cmd/demo prints them, the README shows
// the same tables, and the regression tests run them again and compare, so
// the four can not drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"sync"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/oracle"
	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

// Names are the golden files, in README order.
var Names = []string{"one_check", "new_enemy", "rounding", "groups", "index_lag", "hot_group", "outage", "hedging", "capacity", "load"}

// Run runs one scenario by name.
func Run(name string) any {
	return map[string]func() any{
		"one_check": func() any { return RunOneCheck() },
		"new_enemy": func() any { return RunNewEnemy() },
		"rounding":  func() any { return RunRounding() },
		"groups":    func() any { return RunGroups() },
		"index_lag": func() any { return RunIndexLag() },
		"hot_group": func() any { return RunHotGroup() },
		"outage":    func() any { return RunOutage() },
		"hedging":   func() any { return RunHedging() },
		"capacity":  func() any { return RunCapacity() },
		"load":      func() any { return RunLoad(sim.DefaultWorkload()) },
	}[name]()
}

// stage is a cluster on a virtual clock, with an oracle that sees every
// commit.
type stage struct {
	*ps.Cluster
	clock  *ps.ManualClock
	oracle *oracle.Oracle
	ctx    context.Context
}

func newStage(cfg ps.ClusterConfig) *stage {
	clock := ps.NewManualClock(ps.Epoch)
	cfg.Clock = clock
	cfg.Check.NoHedge = true // a second request needs real time; see the hedging example
	c := must(ps.NewCluster(cfg))
	clock.OnMove(c.Pump)
	return &stage{c, clock, oracle.New(c.Schema), context.Background()}
}

// now is the virtual time since the start.
func (s *stage) now() time.Duration { return s.clock.Now().Sub(ps.Epoch) }

// until moves the clock to t after the start.
func (s *stage) until(t time.Duration) { s.clock.Advance(t - s.now()) }

func (s *stage) write(changes ...ps.Change) string {
	snap := must(s.Main.Write(s.ctx, changes, nil))
	stop(s.oracle.Sync(s.Main))
	return s.Tokens.Issue(snap)
}

func add(tuples ...string) []ps.Change {
	var out []ps.Change
	for _, t := range tuples {
		out = append(out, ps.Change{Add: true, Tuple: ps.MustTuple(t)})
	}
	return out
}

func remove(t string) ps.Change { return ps.Change{Tuple: ps.MustTuple(t)} }

// request builds a check from the text form "doc:x#viewer@user:y".
func request(q, token string) ps.CheckRequest {
	t := ps.MustTuple(q)
	return ps.CheckRequest{Object: t.Object, Relation: t.Relation, User: t.Subject.Object, Token: token}
}

func ask(q string) ps.Ask {
	t := ps.MustTuple(q)
	return ps.Ask{Set: t.Set(), User: t.Subject.Object}
}

func must[T any](v T, err error) T {
	stop(err)
	return v
}

// stop ends an example that went off its script.
func stop(err error) {
	if err != nil {
		panic(err)
	}
}

// ---------------------------------------------------------------- example 1

// CheckTrace is one check with its reasons.
type CheckTrace struct {
	Question string   `json:"question"`
	Note     string   `json:"note"`
	Allowed  bool     `json:"allowed"`
	Source   string   `json:"source"`
	Version  int64    `json:"version"`
	Why      []string `json:"why"`
	Work     ps.Work  `json:"work"`
}

// OneCheck is example 1.
type OneCheck struct {
	Schema string       `json:"schema"`
	Tuples []string     `json:"tuples"`
	Checks []CheckTrace `json:"checks"`
	Expand *ps.Tree     `json:"expand"`
}

// companyTuples is the small world of example 1 and of the README.
var companyTuples = []string{
	"group:eng#member@group:backend#member",
	"group:backend#member@user:bob",
	"group:backend#member@user:carol",
	"folder:company#viewer@group:eng#member",
	"folder:plans#parent@folder:company",
	"doc:roadmap#parent@folder:plans",
	"doc:roadmap#owner@user:alice",
	"doc:roadmap#banned@user:carol",
}

// RunOneCheck follows single checks through the rules.
func RunOneCheck() OneCheck {
	s := newStage(ps.ClusterConfig{})
	out := OneCheck{Schema: ps.DefaultSchema, Tuples: companyTuples}
	s.write(add(companyTuples...)...)
	s.until(10 * time.Second)
	run := func(q, note string) {
		d := must(s.Check(s.ctx, "us-east", request(q, "")))
		out.Checks = append(out.Checks, CheckTrace{q, note, d.Allowed, d.Source, int64(d.Version), d.Why, d.Work})
	}
	run("doc:roadmap#viewer@user:alice", "the owner")
	run("doc:roadmap#viewer@user:bob", "through two folders and two groups")
	run("doc:roadmap#viewer@user:bob", "the same question again")
	run("doc:roadmap#viewer@user:carol", "in the same group, but banned from this document")
	run("folder:plans#viewer@user:carol", "the ban is on the document, not on the folder")
	run("doc:roadmap#viewer@user:dave", "nobody has given Dave anything")
	tree := must(s.Server("us-east", ps.Object{Type: "doc", ID: "roadmap"}).
		Expand(s.ctx, ps.ReadRequest{Object: ps.Object{Type: "doc", ID: "roadmap"}, Relation: "viewer"}))
	out.Expand = tree.Tree
	return out
}

// ---------------------------------------------------------------- example 2

// Entry is one try to open a document.
type Entry struct {
	Region  string  `json:"region"`
	Version string  `json:"variant"`
	AtS     float64 `json:"seconds_after_removal"`
	Allowed bool    `json:"let_in"`
	Used    int64   `json:"evaluated_at_version"`
	Source  string  `json:"source"`
	Wrong   bool    `json:"wrong"`
}

// Enemy is one form of the new enemy problem.
type Enemy struct {
	Story    []string `json:"story"`
	Removed  int64    `json:"removed_at_version"`
	Content  int64    `json:"content_needs_version"`
	Tries    []Entry  `json:"tries"`
	WrongFor []string `json:"variants_that_let_bob_in"`
}

// NewEnemy is example 2.
type NewEnemy struct {
	OldPermission Enemy `json:"a_removed_from_the_document"`
	MixedVersions Enemy `json:"b_removed_from_the_folder"`
}

// enemyVariant is one way to run the service.
type enemyVariant struct {
	name  string
	check ps.CheckConfig
	token bool
}

func enemyVariants() []enemyVariant {
	return []enemyVariant{
		{"cache with a 30 s lifetime, no versions", ps.CheckConfig{BugUnversioned: 30 * time.Second, NoIndex: true}, false},
		{"versions rounded to 5 s, no token", ps.CheckConfig{Rounding: 5 * time.Second}, false},
		{"versions rounded to 5 s, token", ps.CheckConfig{Rounding: 5 * time.Second}, true},
	}
}

// RunNewEnemy plays both forms against three ways to run the service.
func RunNewEnemy() NewEnemy {
	a := Enemy{Story: []string{
		"Bob can view doc:launch, and opens it in every region",
		"11.0 s: Alice removes Bob from doc:launch",
		"11.1 s: new text is saved; its content check returns a token",
		"Bob opens the document again"}}
	b := Enemy{Story: []string{
		"Bob can view folder:projects, and opens doc:old from it in every region",
		"11.0 s: Alice removes Bob from folder:projects",
		"11.1 s: doc:salaries is moved into the folder; a content check returns a token",
		"Bob opens doc:salaries"}}
	for _, v := range enemyVariants() {
		playEnemy(&a, v, add("doc:launch#viewer@user:bob", "doc:launch#owner@user:alice"),
			"doc:launch#viewer@user:bob", "doc:launch#viewer@user:bob", nil, "doc:launch", 200*time.Millisecond, 3*time.Second, 8*time.Second)
		playEnemy(&b, v, add("folder:projects#viewer@user:bob", "doc:old#parent@folder:projects", "doc:salaries#owner@user:alice"),
			"doc:old#viewer@user:bob", "folder:projects#viewer@user:bob", add("doc:salaries#parent@folder:projects"), "doc:salaries", 3*time.Second, 8*time.Second)
	}
	return NewEnemy{a, b}
}

func playEnemy(e *Enemy, v enemyVariant, setup []ps.Change, warm, removed string, move []ps.Change, doc string, tries ...time.Duration) {
	s := newStage(ps.ClusterConfig{Check: v.check, Servers: 1})
	s.write(setup...)
	s.until(10900 * time.Millisecond)
	for _, r := range s.Regions {
		must(s.Check(s.ctx, r.Name, request(warm, "")))
	}
	s.until(11 * time.Second)
	s.write(remove(removed))
	e.Removed = int64(s.oracle.Head())
	s.until(11100 * time.Millisecond)
	if move != nil {
		s.write(move...)
	}
	_, token, err := s.ContentCheck(s.ctx, "us-east", request(doc+"#editor@user:alice", ""))
	stop(err)
	e.Content = int64(must(s.Tokens.Open(token)).Version)
	if !v.token {
		token = ""
	}
	question := doc + "#viewer@user:bob"
	let := false
	for _, at := range tries {
		s.until(11*time.Second + at)
		for _, r := range s.Regions {
			d := must(s.Check(s.ctx, r.Name, request(question, token)))
			may, _ := s.oracle.EverIn(ps.Version(e.Content), s.oracle.Head(), ask(question))
			e.Tries = append(e.Tries, Entry{r.Name, v.name, at.Seconds(), d.Allowed, int64(d.Version), d.Source, d.Allowed && !may})
			let = let || d.Allowed && !may
			s.until(11*time.Second + at) // a far check has moved the clock by its round trip
		}
	}
	if let {
		e.WrongFor = append(e.WrongFor, v.name)
	}
}

// ---------------------------------------------------------------- example 3

// RoundingRow is one rounding step.
type RoundingRow struct {
	RoundingS     float64 `json:"rounding_s"`
	HitPct        float64 `json:"hit_pct"`
	Reads         int64   `json:"store_reads"`
	ReadsPerCheck float64 `json:"store_reads_per_check"`
	MeanDelayS    float64 `json:"mean_delay_s"` // until a removal is seen by a check without a token
	MaxDelayS     float64 `json:"max_delay_s"`
	LetInToken    int     `json:"let_in_right_after_with_token"`
	LetInWithout  int     `json:"let_in_right_after_without_token"`
	Removed       int     `json:"people_removed"`
}

// Rounding is example 3.
type Rounding struct {
	Workload string        `json:"workload"`
	Rows     []RoundingRow `json:"rows"`
}

// RunRounding measures what rounding buys and what it costs.
func RunRounding() Rounding {
	out := Rounding{Workload: "one region with a replication lag of 1 s, 200 checks/s for 60 s by 20 people on 50 documents (Zipf), three writes per second somewhere else"}
	for _, step := range []time.Duration{0, time.Second, 5 * time.Second, 10 * time.Second} {
		row := RoundingRow{RoundingS: step.Seconds()}
		cfg := ps.ClusterConfig{Regions: []ps.RegionConfig{{Name: "eu", Lag: time.Second}}, Servers: 1, Check: ps.CheckConfig{Rounding: step}}
		s := newStage(cfg)
		var setup []ps.Change
		for d := 0; d < 50; d++ {
			setup = append(setup, add(fmt.Sprintf("doc:%d#parent@folder:%d", d, d%10), fmt.Sprintf("folder:%d#viewer@group:staff#member", d%10))...)
		}
		for u := 0; u < 20; u++ {
			setup = append(setup, add(fmt.Sprintf("group:staff#member@user:%d", u))...)
		}
		s.write(distinct(setup)...)
		s.until(5 * time.Second)
		r := rand.New(rand.NewPCG(3, 3))
		pick := sim.Zipf(r, 1.1, 50)
		hits, checks := 0, 60*200
		for i := 0; i < checks; i++ {
			s.until(5*time.Second + time.Duration(i)*5*time.Millisecond)
			if i%67 == 0 {
				s.write(add(fmt.Sprintf("doc:other#viewer@user:guest-%d", i))...)
			}
			d := must(s.Check(s.ctx, "eu", request(fmt.Sprintf("doc:%d#viewer@user:%d", pick(), r.IntN(20)), "")))
			if d.Source == ps.SourceCache {
				hits++
			}
		}
		row.Reads = s.Servers["eu"][0].Shared.Stats().Reads
		row.ReadsPerCheck = sim.Round(float64(row.Reads)/float64(checks), 2)
		row.HitPct = sim.Round(100*float64(hits)/float64(checks), 1)
		removalDelay(cfg, &row)
		out.Rows = append(out.Rows, row)
	}
	return out
}

// removalDelay removes 40 people at different moments and polls without a
// token until the removal is seen.
func removalDelay(cfg ps.ClusterConfig, row *RoundingRow) {
	const people = 40
	var mean, longest float64
	s := newStage(cfg)
	for i := 0; i < people; i++ {
		q := fmt.Sprintf("doc:x#viewer@user:%d", i)
		s.write(add(q)...)
		s.until(s.now() + 20*time.Second + time.Duration(i)*377*time.Millisecond)
		token := s.write(remove(q))
		start := s.now()
		row.LetInToken += sim.One(must(s.Check(s.ctx, "eu", request(q, token))).Allowed)
		row.LetInWithout += sim.One(must(s.Check(s.ctx, "eu", request(q, ""))).Allowed)
		for must(s.Check(s.ctx, "eu", request(q, ""))).Allowed {
			s.until(s.now() + 50*time.Millisecond)
		}
		took := (s.now() - start).Seconds()
		mean += took / people
		longest = max(longest, took)
	}
	row.MeanDelayS, row.MaxDelayS, row.Removed = sim.Round(mean, 2), sim.Round(longest, 2), people
}

func distinct(changes []ps.Change) []ps.Change {
	seen := map[ps.Change]bool{}
	var out []ps.Change
	for _, c := range changes {
		if !seen[c] {
			seen[c] = true
			out = append(out, c)
		}
	}
	return out
}

// ---------------------------------------------------------------- example 4

// GroupRow compares the walk and the index for one shape of groups.
type GroupRow struct {
	Shape      string  `json:"shape"`
	Groups     int     `json:"groups"`
	WalkReads  int     `json:"walk_reads"`
	WalkTrips  int     `json:"walk_trips"`
	WalkMs     float64 `json:"walk_ms"`
	IndexMs    float64 `json:"index_ms"`
	Nested     int     `json:"index_group_entries"`
	JoinCost   int64   `json:"entries_touched_by_adding_a_person"`
	AttachCost int64   `json:"entries_touched_by_attaching_the_top_group"`
}

// Groups is example 4.
type Groups struct {
	Setup string     `json:"setup"`
	Rows  []GroupRow `json:"rows"`
}

// RunGroups checks for a person who is in none of the groups: the walk then
// has to look at all of them.
func RunGroups() Groups {
	out := Groups{Setup: "a check that ends in a no, so that every group has to be ruled out; a round trip to the store takes 3 ms, a question to the index 0.5 ms"}
	chain := func(depth int) []string {
		var t []string
		for i := 1; i < depth; i++ {
			t = append(t, fmt.Sprintf("group:g%d#member@group:g%d#member", i-1, i))
		}
		return t
	}
	flat := func(width int) []string {
		var t []string
		for i := 1; i < width; i++ {
			t = append(t, fmt.Sprintf("group:g0#member@group:g%d#member", i))
		}
		return t
	}
	tree := func(n, children int) []string {
		var t []string
		for i := 1; i < n; i++ {
			t = append(t, fmt.Sprintf("group:g%d#member@group:g%d#member", (i-1)/children, i))
		}
		return t
	}
	for _, x := range []struct {
		shape  string
		groups int
		tuples []string
	}{
		{"1 group", 1, nil},
		{"chain, 5 deep", 5, chain(5)},
		{"chain, 20 deep", 20, chain(20)},
		{"flat, 100 wide", 100, flat(100)},
		{"flat, 1,000 wide", 1000, flat(1000)},
		{"tree, 1,000 groups, 10 each", 1000, tree(1000, 10)},
	} {
		out.Rows = append(out.Rows, groupRow(x.shape, x.groups, x.tuples))
	}
	return out
}

func groupRow(shape string, groups int, tuples []string) GroupRow {
	row := GroupRow{Shape: shape, Groups: groups}
	const trip = 3 * time.Millisecond
	run := func(noIndex bool) ps.Decision {
		s := newStage(ps.ClusterConfig{Regions: []ps.RegionConfig{{Name: "eu"}}, Servers: 1, Check: ps.CheckConfig{NoIndex: noIndex}})
		for _, x := range s.Regions[0].Replicas {
			x.SetDelay(func() time.Duration { return trip })
		}
		s.write(append(add(tuples...), add(fmt.Sprintf("group:g%d#member@user:insider", groups-1))...)...)
		s.until(time.Second)
		d := must(s.Check(s.ctx, "eu", request("group:g0#member@user:stranger", "")))
		if noIndex {
			row.WalkMs = sim.Millis(time.Duration(d.Work.Trips) * trip)
			return d
		}
		index := s.Regions[0].Index
		before := index.Stats()
		row.Nested = before.Nested
		s.write(add("group:g0#member@user:new")...)
		s.until(2 * time.Second)
		joined := index.Stats()
		row.JoinCost = joined.Touched - before.Touched
		s.write(add("group:all#member@group:g0#member")...)
		s.until(3 * time.Second)
		row.AttachCost = index.Stats().Touched - joined.Touched
		row.IndexMs = sim.Millis(time.Duration(d.Work.Trips)*trip + time.Duration(d.Work.Index)*sim.IndexTime)
		return d
	}
	walk := run(true)
	run(false)
	row.WalkReads, row.WalkTrips = walk.Work.Reads, walk.Work.Trips
	return row
}

// ---------------------------------------------------------------- example 5

// LagRow is half a second of example 5.
type LagRow struct {
	AtS     float64 `json:"t_s"`
	Event   string  `json:"event,omitempty"`
	Head    int64   `json:"newest_version"`
	Index   int64   `json:"index_version"`
	ByIndex int     `json:"answered_by_index"`
	ByWalk  int     `json:"answered_by_walk"`
	Wrong   int     `json:"wrong"`
}

// IndexLag is example 5.
type IndexLag struct {
	Setup    string   `json:"setup"`
	Rows     []LagRow `json:"rows"`
	Rebuilds int      `json:"rebuilds"`
	// Bug is the same run with an index that answers whatever it knows.
	BugWrong int `json:"wrong_if_the_index_ignores_versions"`
}

// RunIndexLag stops the index while groups change, starts it again, and
// then loses the log it needs.
func RunIndexLag() IndexLag {
	out := IndexLag{Setup: "every half second one person joins or leaves a group and 20 checks run at the newest version; the index stops at 2 s, starts at 4 s, stops at 6 s, and the log is lost before it starts again at 8 s"}
	out.Rows, out.Rebuilds = indexLag(false)
	rows, _ := indexLag(true)
	for _, r := range rows {
		out.BugWrong += r.Wrong
	}
	return out
}

func indexLag(bug bool) ([]LagRow, int) {
	s := newStage(ps.ClusterConfig{Regions: []ps.RegionConfig{{Name: "eu"}}, Servers: 1, Check: ps.CheckConfig{NoCache: true}})
	index := s.Regions[0].Index
	index.AnyVersion = bug
	var setup []string
	for g := 1; g < 13; g++ {
		setup = append(setup, fmt.Sprintf("group:g%d#member@group:g%d#member", (g-1)/3, g))
	}
	for u := 0; u < 20; u++ {
		setup = append(setup, fmt.Sprintf("group:g%d#member@user:%d", u%13, u))
	}
	s.write(add(append(setup, "doc:x#viewer@group:g0#member")...)...)
	s.until(time.Second)
	r := rand.New(rand.NewPCG(5, 5))
	in := map[int]bool{}
	var rows []LagRow
	for i := 0; i < 18; i++ {
		row := LagRow{AtS: 1 + 0.5*float64(i)}
		switch row.AtS {
		case 2:
			row.Event = "index stops"
			index.Stop()
		case 4:
			row.Event = "index starts"
			index.Start()
		case 6:
			row.Event = "index stops"
			index.Stop()
		case 8:
			row.Event = "log lost, index starts"
			s.Main.TrimLog(s.oracle.Head())
			index.Start()
		}
		u := r.IntN(20)
		t := ps.MustTuple(fmt.Sprintf("group:g%d#member@user:%d", u%13, u))
		s.write(ps.Change{Add: in[u], Tuple: t})
		in[u] = !in[u]
		s.Pump()
		row.Head, row.Index = int64(s.oracle.Head()), int64(index.Stats().Applied)
		for k := 0; k < 20; k++ {
			q := fmt.Sprintf("doc:x#viewer@user:%d", k)
			d := must(s.Check(s.ctx, "eu", request(q, "")))
			if d.Source == ps.SourceIndex {
				row.ByIndex++
			} else {
				row.ByWalk++
			}
			row.Wrong += sim.One(d.Allowed != s.oracle.Allowed(d.Version, ask(q)))
		}
		rows = append(rows, row)
		s.until(s.now() + 500*time.Millisecond)
	}
	return rows, index.Stats().Rebuilds
}

// ---------------------------------------------------------------- example 6

// HotRow is one way to serve 1,000 checks at once.
type HotRow struct {
	Users  string `json:"users"`
	Mode   string `json:"mode"`
	Checks int    `json:"checks"`
	Reads  int64  `json:"store_reads"`
	Joined int64  `json:"waited_for_another_read"`
	Whole  int64  `json:"whole_set_reads"`
	Yes    int    `json:"allowed"`
}

// HotGroup is example 6.
type HotGroup struct {
	Setup string   `json:"setup"`
	Rows  []HotRow `json:"rows"`
}

// heldBackend holds every read back until release is closed, so that all
// checks of the example really are under way at the same time.
type heldBackend struct {
	*ps.Tuples
	release chan struct{}
}

func (h heldBackend) Read(ctx context.Context, v ps.Version, qs []ps.Query) ([]ps.Result, error) {
	<-h.release
	return h.Tuples.Read(ctx, v, qs)
}

// RunHotGroup sends 1,000 checks for one group at the same moment, with
// real goroutines.
func RunHotGroup() HotGroup {
	const checks = 1000
	out := HotGroup{Setup: "1,000 checks for one group of 500 people at the same moment, index off, nothing cached yet"}
	tuples := ps.NewTuples()
	var changes []ps.Change
	for u := 0; u < 500; u++ {
		changes = append(changes, add(fmt.Sprintf("group:all#member@user:%d", u))...)
	}
	tuples.Apply(1, changes)
	for _, x := range []struct {
		users, mode string
		same, off   bool
		hot         int
	}{
		{"one person", "no lock table", true, true, 16},
		{"one person", "lock table", true, false, 16},
		{"1,000 people", "no lock table", false, true, 16},
		{"1,000 people", "lock table, one read per person", false, false, 1 << 30},
		{"1,000 people", "lock table, hot group read whole", false, false, 16},
	} {
		held := heldBackend{tuples, make(chan struct{})}
		table := ps.NewLockTable(held, 10000, x.hot)
		table.Off = x.off
		e := ps.NewEvaluator(ps.MustSchema(ps.DefaultSchema), table, nil, nil, ps.DefaultLimits())
		answers := make([]bool, checks)
		var wg sync.WaitGroup
		for i := range answers {
			wg.Add(1)
			go func() {
				defer wg.Done()
				u := i
				if x.same {
					u = 7
				}
				a, _, err := e.Check(context.Background(), ps.Snapshot{Version: 1}, ask(fmt.Sprintf("group:all#member@user:%d", u)))
				stop(err)
				answers[i] = a.Allowed
			}()
		}
		// Every check asks two things: is the person stored in the group, and
		// which groups are? Wait until all of them have asked.
		for st := table.Stats(); st.Reads+st.Joined < 2*checks; st = table.Stats() {
			time.Sleep(time.Millisecond)
		}
		close(held.release)
		wg.Wait()
		row := HotRow{Users: x.users, Mode: x.mode, Checks: checks}
		st := table.Stats()
		row.Reads, row.Joined, row.Whole = st.Reads, st.Joined, st.Hot
		for _, yes := range answers {
			if yes {
				row.Yes++
			}
		}
		out.Rows = append(out.Rows, row)
	}
	return out
}

// ---------------------------------------------------------------- example 7

// OutageRow is one second of example 7.
type OutageRow struct {
	Second    int    `json:"second"`
	Event     string `json:"event,omitempty"`
	Breaker   string `json:"breaker"`
	Tried     int64  `json:"store_calls"`
	Fresh     int    `json:"answered_with_the_store"`
	Cached    int    `json:"answered_from_cache"`
	Refused   int    `json:"refused"`
	Wrong     int    `json:"wrong"`
	SlowestMs int    `json:"slowest_ms"`
}

// Outage is example 7.
type Outage struct {
	Setup   string         `json:"setup"`
	Rows    []OutageRow    `json:"rows"`
	Reasons map[string]int `json:"refused_because"`
}

// RunOutage lets the whole store hang for eight seconds.
func RunOutage() Outage {
	out := Outage{Setup: "main region only, 40 checks/s; half of them for 20 documents that everybody opens, half for documents nobody has opened lately; the store stops answering from second 3 to second 11; breaker: 5 failures, 2 s open, 200 ms read timeout",
		Reasons: map[string]int{}}
	s := newStage(ps.ClusterConfig{Regions: []ps.RegionConfig{{Name: "us-east"}}, Servers: 1, Replicas: 1,
		Check: ps.CheckConfig{Rounding: time.Second, MainRead: 200 * time.Millisecond}})
	var setup []ps.Change
	for d := 0; d < 1000; d++ {
		setup = append(setup, add(fmt.Sprintf("doc:%d#viewer@user:%d", d, d%7))...)
	}
	s.write(setup...)
	s.until(time.Second)
	server := s.Servers["us-east"][0]
	calls := func() int64 { return s.Main.Calls() + s.Regions[0].Replicas[0].Calls() }
	r := rand.New(rand.NewPCG(7, 7))
	for sec := 1; sec <= 15; sec++ {
		start := time.Duration(sec) * time.Second
		s.until(start)
		row := OutageRow{Second: sec}
		switch sec {
		case 3:
			row.Event = "store hangs"
			stop(s.Break(ps.LabRequest{Do: "store-hang"}))
		case 11:
			row.Event = "store works again"
			stop(s.Break(ps.LabRequest{Do: "store-up"}))
		}
		before := calls()
		for i := 0; i < 40; i++ {
			s.until(start + time.Duration(i)*25*time.Millisecond)
			doc := r.IntN(20)
			if i%2 == 1 {
				doc = 20 + r.IntN(980)
			}
			q := fmt.Sprintf("doc:%d#viewer@user:%d", doc, r.IntN(7))
			// Each request has its own meter: they overlap in time.
			meter := &ps.Meter{}
			d, err := server.Check(ps.WithMeter(s.ctx, meter), request(q, ""))
			row.SlowestMs = max(row.SlowestMs, int(meter.Elapsed().Milliseconds()))
			switch {
			case err != nil:
				row.Refused++
				out.Reasons[d.Refused]++
			case d.Source == ps.SourceCache || d.Source == ps.SourceOld:
				row.Cached++
			default:
				row.Fresh++
			}
			row.Wrong += sim.One(err == nil && d.Allowed != s.oracle.Allowed(d.Version, ask(q)) || err != nil && d.Allowed)
		}
		row.Tried = calls() - before
		row.Breaker = server.Store.Local.State().String()
		out.Rows = append(out.Rows, row)
	}
	return out
}

// ---------------------------------------------------------------- example 8

// HedgeRow is one hedging policy.
type HedgeRow struct {
	Policy   string  `json:"policy"`
	P50Ms    float64 `json:"p50_ms"`
	P99Ms    float64 `json:"p99_ms"`
	P999Ms   float64 `json:"p999_ms"`
	ExtraPct float64 `json:"extra_reads_pct"`
}

// Hedging is example 8.
type Hedging struct {
	Setup string     `json:"setup"`
	Rows  []HedgeRow `json:"rows"`
}

// RunHedging measures 20,000 replica reads with and without a second
// request.
func RunHedging() Hedging {
	const n = 20000
	out := Hedging{Setup: "20,000 reads from a replica; 1 in 100 takes 30 to 60 ms, the others 1.5 ms and up; the second request goes out after the 95th percentile of recent reads, or after a fixed time"}
	for _, x := range []struct {
		name       string
		percentile float64
		fixed      time.Duration
	}{{"no second request", 0, 0}, {"after the 95th percentile", 95, 0}, {"after 20 ms", 0, 20 * time.Millisecond}} {
		r := rand.New(rand.NewPCG(8, 8))
		h := ps.NewHedge(nil, orDefault(x.fixed, 20*time.Millisecond))
		h.Percentile = x.percentile
		ms := make([]float64, n)
		for i := range ms {
			switch {
			case x.percentile > 0:
				ms[i] = sim.Millis(sim.HedgedTime(h, r))
			case x.fixed > 0:
				took := sim.StoreTime(r)
				if took > x.fixed && h.Take() {
					took = min(took, x.fixed+sim.StoreTime(r))
				}
				h.Observe(took)
				ms[i] = sim.Millis(took)
			default:
				ms[i] = sim.Millis(sim.StoreTime(r))
			}
		}
		sort.Float64s(ms)
		out.Rows = append(out.Rows, HedgeRow{x.name, sim.Percentile(ms, 50), sim.Percentile(ms, 99), sim.Percentile(ms, 99.9),
			sim.Round(100*float64(h.Sent())/n, 2)})
	}
	return out
}

func orDefault(d, def time.Duration) time.Duration {
	if d == 0 {
		return def
	}
	return d
}

// ---------------------------------------------------------- capacity plan

// CapacityRow sizes the service for one level of traffic, all regions
// together unless it says otherwise.
type CapacityRow struct {
	Name          string  `json:"name"`
	Checks        int64   `json:"peak_checks_per_second"`
	Tuples        int64   `json:"tuples"`
	Writes        int64   `json:"writes_per_second"`
	QueriesPerSec int64   `json:"tuple_queries_per_second"`
	CheckServers  int64   `json:"check_servers"`
	Replicas      int64   `json:"replicas_per_region"`
	StoreGB       float64 `json:"gb_per_copy"`
	CacheGB       float64 `json:"answer_cache_gb_per_region"`
	IndexGB       float64 `json:"index_gb_per_region"`
	LogMB         float64 `json:"log_mb"`
}

// Capacity is the plan at 1x, 10x and 100x.
type Capacity struct {
	Assumptions []string      `json:"assumptions"`
	Rows        []CapacityRow `json:"rows"`
}

// What the plan assumes. The first two are measured by the load simulation
// (cache + index); the others are guesses to be replaced by measurements.
const (
	planQueries     = 5.4   // tuple queries per check
	planHits        = 0.42  // whole checks answered from the cache
	planPerServer   = 3000  // checks per second one check server does at 60% load
	planPerReplica  = 50000 // tuple queries per second one replica does
	planTupleBytes  = 250   // one version range with its keys and index entries
	planAnswerBytes = 300
	planIndexBytes  = 60
	planLogBytes    = 400
)

// RunCapacity works the plan out.
func RunCapacity() Capacity {
	out := Capacity{Assumptions: []string{
		"5.4 tuple queries per check and 42% cache hits, as the load simulation measures them for cache + index",
		"three regions with a third of the traffic each",
		"3,000 checks/s per check server at 60% load, 50,000 tuple queries/s per replica, and one more of each than needed, so that one may fail",
		"250 bytes per stored tuple, 300 per cached answer, 60 per index entry with one entry for every two tuples, 400 per commit in the log",
		"answers of the current and the previous 5 s window are worth keeping; the log is kept for 5 minutes",
	}}
	up := func(x float64) int64 { return int64(math.Ceil(x)) }
	const regions = 3.0
	for i, name := range []string{"1x", "10x", "100x"} {
		times := int64(math.Pow(10, float64(i)))
		r := CapacityRow{Name: name, Checks: 10_000 * times, Tuples: 50_000_000 * times, Writes: 100 * times}
		perRegion := float64(r.Checks) / regions
		r.QueriesPerSec = int64(math.Round(float64(r.Checks) * planQueries))
		r.CheckServers = regions * max(3, up(perRegion/planPerServer)+1)
		r.Replicas = max(2, up(perRegion*planQueries/planPerReplica)+1)
		r.StoreGB = sim.Round(float64(r.Tuples)*planTupleBytes/1e9, 1)
		r.CacheGB = sim.Round(perRegion*(1-planHits)*10*planAnswerBytes/1e9, 2)
		r.IndexGB = sim.Round(float64(r.Tuples)/2*planIndexBytes/1e9, 1)
		r.LogMB = sim.Round(float64(r.Writes)*300*planLogBytes/1e6, 0)
		out.Rows = append(out.Rows, r)
	}
	return out
}

// ------------------------------------------------------------- load test

// Load is the simulation behind make load-test.
type Load struct {
	Workload sim.Workload `json:"workload"`
	Results  []sim.Result `json:"results"`
}

// RunLoad plays the workload against all variants.
func RunLoad(w sim.Workload) Load { return Load{w, sim.RunAll(w)} }

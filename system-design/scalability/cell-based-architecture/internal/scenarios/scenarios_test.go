// Tests of the reports. The numbers themselves are compared in
// tests/regression.
//
// Author: Animesh Kumar Dubey

package scenarios

import (
	"strings"
	"testing"

	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
)

func TestReportCountsWhatIsWrong(t *testing.T) {
	bad := Capacity{CellRate: 1, Plans: []Plan{{Level: "1x", Rate: 10, Cells: 2}}}
	var out strings.Builder
	if n := Report(&out, "capacity", bad); n != 1 || !strings.Contains(out.String(), "FAIL: 1x: too few cells") || strings.Contains(out.String(), "ok:") {
		t.Errorf("%d\n%s", n, out.String())
	}
	out.Reset()
	if n := Report(&out, "capacity", RunCapacity()); n != 0 || !strings.Contains(out.String(), "ok: capacity") || !strings.Contains(out.String(), "| Customers | 10,000 | 100,000 | 1,000,000 |") {
		t.Errorf("%d\n%s", n, out.String())
	}
}

// Every example notices results that contradict the README.
func TestWrongResultsAreNoticed(t *testing.T) {
	points := []sim.SizePoint{{Done: 100}, {Done: 99}}
	row := Watch7{Refused: 1}
	for name, r := range map[string]Result{
		"status":            OneRequest{Calls: []OneCall{{Status: 500}}},
		"forged":            OneRequest{Calls: []OneCall{{Status: 201, Seen: []Seen{{Customer: "globex"}}}}},
		"radius":            BlastRadius{Rows: []BlastRow{{Blast: sim.Blast{Cells: 4, CellsHit: 1, HitPct: 60}}}},
		"limit":             BlastRadius{Rows: make([]BlastRow, 6, 7)[:0:7]},
		"no collapse":       CellSize{Points: points, Limits: make([]SizeLimit, 4)},
		"safe shortcuts":    MoveExample{Ways: make([]MoveWay, 5)},
		"unsafe four steps": MoveExample{Ways: []MoveWay{{Verdict: ledger.Verdict{Lost: 1}}, {}, {}, {}, {}}, NeighborMs: 5},
		"crash":             MoverCrash{Rows: []CrashRow{{Outcome: "went on", Cell: "cell-1", OK: true}}},
		"release":           ReleaseExample{Rows: []sim.Rollout{{FoundMin: -1}}, Bakes: []BakeRow{{}}},
		"store":             MapStoreDown{Rows: []Watch7{row, row, row, row, row, row, row, row}},
		"day":               Days{Rows: make([]sim.Day, 3)},
	} {
		if b, ok := r.(BlastRadius); ok && len(b.Rows) == 0 {
			rows := []BlastRow{}
			for _, n := range []int{1, 4, 10, 1, 4, 10, 1} {
				rows = append(rows, BlastRow{Blast: sim.Blast{Cells: n, CellsHit: 1, HitPct: 100 / float64(n), Hit: 5}})
			}
			r = BlastRadius{Rows: rows}
		}
		if len(r.Wrong()) == 0 {
			t.Errorf("%s: nothing noticed", name)
		}
	}
}

func TestCheckStopsTheProgram(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Error("an error was ignored")
		}
	}()
	check(errPower)
}

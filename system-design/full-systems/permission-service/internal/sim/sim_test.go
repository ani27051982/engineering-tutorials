// Tests for the simulation and the short HTTP run.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"math/rand/v2"
	"net/http"
	"reflect"
	"strings"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
)

func small() Workload {
	w := DefaultWorkload()
	w.Seconds, w.ChecksPerSec, w.Leavers, w.Joiners, w.Active, w.Docs = 8, 150, 20, 20, 60, 400
	return w
}

func TestTokensAreWhatKeepsRemovedPeopleOut(t *testing.T) {
	res := RunAll(small())
	for i, r := range res {
		if r.NotAtVersion != 0 || r.Refused != 0 || r.Allowed+r.Denied != r.Checks {
			t.Errorf("%s: %+v", r.Name, r)
		}
		if ignored := i == 3; ignored != (r.WrongAllowed > 0) || ignored != (r.WrongDenied > 0) {
			t.Errorf("%s: %d wrongly allowed, %d wrongly denied", r.Name, r.WrongAllowed, r.WrongDenied)
		}
	}
	if !(res[0].StoreReads > res[1].StoreReads && res[1].StoreReads > res[2].StoreReads) {
		t.Errorf("reads %d, %d, %d", res[0].StoreReads, res[1].StoreReads, res[2].StoreReads)
	}
}

func TestSimulationIsDeterministic(t *testing.T) {
	w := small()
	v := Variants(w)[2]
	if a, b := Run(w, v), Run(w, v); !reflect.DeepEqual(a, b) {
		t.Errorf("\n%+v\n%+v", a, b)
	}
}

// If the main region cannot be reached in time, the visit is refused.
func TestARequestThatTakesTooLongIsRefused(t *testing.T) {
	w := small()
	w.Seconds, w.TimeoutMs = 2, 5
	r := Run(w, Variants(w)[2])
	if r.Refused == 0 || r.WrongAllowed != 0 {
		t.Errorf("%+v", r)
	}
}

func TestHedgingCutsTheTail(t *testing.T) {
	r := rand.New(rand.NewPCG(1, 1))
	h := ps.NewHedge(nil, 20*time.Millisecond)
	slow, slowHedged := 0, 0
	for i := 0; i < 5000; i++ {
		if StoreTime(r) > 25*time.Millisecond {
			slow++
		}
		if HedgedTime(h, r) > 25*time.Millisecond {
			slowHedged++
		}
	}
	if slow < 25 || slowHedged > slow/5 {
		t.Errorf("%d slow reads, %d with a second request", slow, slowHedged)
	}
}

func TestZipfPrefersTheFirst(t *testing.T) {
	pick := Zipf(rand.New(rand.NewPCG(1, 1)), 1, 10)
	n := make([]int, 10)
	for i := 0; i < 10000; i++ {
		n[pick()]++
	}
	if n[0] < 3000 || n[9] > 700 || n[9] == 0 {
		t.Errorf("%v", n)
	}
}

func TestCheckStopsTheRun(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Error("an error was ignored")
		}
	}()
	check(expectOK(http.StatusOK, nil))
	check(expectOK(http.StatusServiceUnavailable, nil))
}

func TestRealHTTPRun(t *testing.T) {
	cfg := DefaultHTTPConfig()
	cfg.Clients, cfg.Requests, cfg.Removals = 8, 60, 10
	r := RunHTTP(cfg)
	if !r.OK() || r.Checks != 480 || r.Visits != 30 || !strings.HasSuffix(r.String(), "PASS\n") {
		t.Errorf("%+v", r)
	}
	r.LetIn = 1
	if r.OK() || !strings.HasSuffix(r.String(), "FAIL\n") {
		t.Error("a removed person got in, and that is fine?")
	}
}

func TestJudgeCountsRefusedAndWrongAnswers(t *testing.T) {
	c, err := ps.NewCluster(ps.ClusterConfig{})
	if err != nil {
		t.Fatal(err)
	}
	q := ps.CheckRequest{Object: object("doc", 1), Relation: "viewer", User: object("user", 1)}
	stale := q
	stale.Token = c.Tokens.Issue(ps.Snapshot{Version: 7, AsOf: time.Now()})
	answer := func(yes bool) ps.CheckResponse { return ps.CheckResponse{Allowed: yes, Explain: &ps.Explanation{}} }
	refused, wrong := judge(c, []seenAnswer{{q, 200, answer(false)}, {q, 503, ps.CheckResponse{}}, {q, 200, answer(true)}, {stale, 200, answer(false)}})
	if refused != 1 || wrong != 2 {
		t.Errorf("%d refused, %d wrong", refused, wrong)
	}
}

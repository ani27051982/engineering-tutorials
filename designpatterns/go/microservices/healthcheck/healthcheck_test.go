// Unit tests for healthcheck.go in the healthcheck package.
//
// Author: Animesh Kumar Dubey

package healthcheck_test

import (
	"errors"
	"strings"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/healthcheck"
)

type clock struct{ t time.Time }

func (c *clock) Now() time.Time { return c.t }
func (c *clock) SetMS(ms int64) { c.t = time.UnixMilli(ms) }

// switchCheck answers whatever the test sets and counts its runs.
type switchCheck struct {
	result healthcheck.CheckResult
	runs   int
}

func (s *switchCheck) check() (healthcheck.CheckResult, error) {
	s.runs++
	return s.result, nil
}

func rig(t *testing.T, ttl time.Duration) (*healthcheck.Checker, *switchCheck, *switchCheck, *clock) {
	t.Helper()
	c := &clock{t: time.UnixMilli(0)}
	h, err := healthcheck.New(c.Now, ttl, nil)
	if err != nil {
		t.Fatal(err)
	}
	db := &switchCheck{result: healthcheck.Up("ok")}
	recs := &switchCheck{result: healthcheck.Up("ok")}
	_ = h.Register("database", true, db.check)
	_ = h.Register("recommendations", false, recs.check)
	return h, db, recs, c
}

func TestAllUp(t *testing.T) {
	h, _, _, _ := rig(t, 0)
	r := h.Readiness()
	if r.Status != healthcheck.StatusUp || r.HTTPStatus != 200 {
		t.Fatalf("got %v %d", r.Status, r.HTTPStatus)
	}
	want := healthcheck.ComponentHealth{Name: "database", Status: healthcheck.StatusUp, Critical: true, Details: "ok"}
	if r.Components["database"] != want {
		t.Fatalf("database %+v", r.Components["database"])
	}
}

func TestNonCriticalDownIsDegradedButStill200(t *testing.T) {
	h, _, recs, _ := rig(t, 0)
	recs.result = healthcheck.Down("engine timeout")
	r := h.Readiness()
	if r.Status.String() != "DEGRADED" || r.HTTPStatus != 200 || r.Components["recommendations"].Details != "engine timeout" {
		t.Fatalf("got %+v", r)
	}
}

func TestCriticalDownIs503ButLivenessStays200(t *testing.T) {
	h, db, _, _ := rig(t, 0)
	db.result = healthcheck.Down("connection refused")
	if r := h.Readiness(); r.HTTPStatus != 503 {
		t.Fatalf("readiness %d", r.HTTPStatus)
	}
	if r := h.Liveness(); r.Status != healthcheck.StatusUp || r.HTTPStatus != 200 || len(r.Components) != 0 {
		t.Fatalf("liveness %+v", r)
	}
	if db.runs != 1 {
		t.Fatalf("liveness ran the database check: %d runs", db.runs)
	}
}

func TestResultsAreCachedForTheTTL(t *testing.T) {
	h, db, _, c := rig(t, time.Second)
	h.Readiness()
	db.result = healthcheck.Down("gone")
	c.SetMS(999)
	if h.Readiness().Status != healthcheck.StatusUp {
		t.Fatal("cache not used")
	}
	c.SetMS(1000)
	if h.Readiness().Status != healthcheck.StatusDown || db.runs != 2 {
		t.Fatalf("cache not expired, runs=%d", db.runs)
	}
}

func TestFailingOrPanickingCheckIsDown(t *testing.T) {
	h, _ := healthcheck.New(time.Now, 0, nil)
	_ = h.Register("database", true, func() (healthcheck.CheckResult, error) {
		return healthcheck.CheckResult{}, errors.New("pool exhausted")
	})
	_ = h.Register("cache", false, func() (healthcheck.CheckResult, error) { panic("nil map") })
	r := h.Readiness()
	if r.Status != healthcheck.StatusDown || !strings.Contains(r.Components["database"].Details, "pool exhausted") ||
		!strings.Contains(r.Components["cache"].Details, "nil map") {
		t.Fatalf("got %+v", r)
	}
}

func TestBrokenProcessFailsLiveness(t *testing.T) {
	alive := true
	h, _ := healthcheck.New(time.Now, 0, func() (healthcheck.CheckResult, error) {
		if alive {
			return healthcheck.Up(""), nil
		}
		return healthcheck.Down("deadlock"), nil
	})
	if h.Liveness().HTTPStatus != 200 {
		t.Fatal("alive process not 200")
	}
	alive = false
	if r := h.Liveness(); r.Status != healthcheck.StatusDown || r.HTTPStatus != 503 {
		t.Fatalf("got %+v", r)
	}
}

func TestNoComponentsIsUp(t *testing.T) {
	h, _ := healthcheck.New(time.Now, 0, nil)
	if r := h.Readiness(); r.Status != healthcheck.StatusUp || r.HTTPStatus != 200 || len(r.Components) != 0 {
		t.Fatalf("got %+v", r)
	}
}

func TestRegistrationErrors(t *testing.T) {
	h, db, _, _ := rig(t, 0)
	if err := h.Register("database", false, db.check); !errors.Is(err, healthcheck.ErrDuplicateComponent) {
		t.Errorf("duplicate: %v", err)
	}
	if err := h.Register("", false, db.check); !errors.Is(err, healthcheck.ErrEmptyName) {
		t.Errorf("empty: %v", err)
	}
	if _, err := healthcheck.New(time.Now, -time.Millisecond, nil); !errors.Is(err, healthcheck.ErrInvalidTTL) {
		t.Errorf("ttl: %v", err)
	}
}

// Tests for the examples keep their claims, and the claims can fail.
//
// Author: Animesh Kumar Dubey

package scenarios

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

func TestEveryExampleHoldsItsClaims(t *testing.T) {
	for _, name := range Names[:len(Names)-1] {
		result := Run(name)
		if bad := Check(result); len(bad) > 0 {
			t.Errorf("%s: %s", name, strings.Join(bad, "; "))
		}
		if len(Sections(result)) == 0 {
			t.Errorf("%s has no table", name)
		}
	}
}

// The claims must be able to fail, or they say nothing.
func TestClaimsCanFail(t *testing.T) {
	load := Load{Results: make([]sim.Result, 4)}
	load.Results[1].WrongAllowed = 1
	var out strings.Builder
	if n := Report(&out, "load", load); n != 2 || strings.Count(out.String(), "FAIL:") != 2 { // the second variant let somebody in, the fourth did not
		t.Errorf("%d: %s", n, out.String())
	}
	if Sections("something else") != nil || Check("something else") != nil {
		t.Error("only results have tables")
	}
}

func TestNumbersInTables(t *testing.T) {
	for n, want := range map[int]string{0: "0", 999: "999", 1000: "1,000", 1234567: "1,234,567"} {
		if got := count(n); got != want {
			t.Errorf("%d: %q", n, got)
		}
	}
}

func TestStopEndsAnExample(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Error("an error was ignored")
		}
	}()
	stop(errTest{})
}

type errTest struct{}

func (errTest) Error() string { return "off the script" }

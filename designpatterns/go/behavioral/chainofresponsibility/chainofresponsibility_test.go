// Unit tests for chainofresponsibility.go in the chainofresponsibility package.
//
// Author: Animesh Kumar Dubey

package chainofresponsibility_test

import (
	"errors"
	"reflect"
	"testing"

	cor "tutorials/designpatterns/behavioral/chainofresponsibility"
)

func TestDefaultChainOrderAndLimits(t *testing.T) {
	var names []string
	var limits []int64
	for h := cor.DefaultChain(); h != nil; h = h.NextHandler() {
		names = append(names, h.Name())
		limits = append(limits, h.LimitCents())
	}
	if !reflect.DeepEqual(names, []string{"TeamLead", "Manager", "Director"}) {
		t.Fatalf("names = %v", names)
	}
	if !reflect.DeepEqual(limits, []int64{100_000, 500_000, 2_000_000}) {
		t.Fatalf("limits = %v", limits)
	}
}

func TestInclusiveLimits(t *testing.T) {
	cases := []struct {
		amount int64
		by     string
		path   []string
	}{
		{0, "TeamLead", []string{"TeamLead"}},
		{100_000, "TeamLead", []string{"TeamLead"}},
		{100_001, "Manager", []string{"TeamLead", "Manager"}},
		{500_000, "Manager", []string{"TeamLead", "Manager"}},
		{2_000_000, "Director", []string{"TeamLead", "Manager", "Director"}},
	}
	for _, c := range cases {
		got, err := cor.Approve(cor.DefaultChain(), c.amount)
		if err != nil || got.ApprovedBy != c.by || !reflect.DeepEqual(got.Path, c.path) || !got.Approved() {
			t.Errorf("Approve(%d) = %+v, %v; want %s %v", c.amount, got, err, c.by, c.path)
		}
	}
}

func TestOverEveryLimitIsRejectedWithFullPath(t *testing.T) {
	got, err := cor.Approve(cor.DefaultChain(), 2_000_001)
	if err != nil || got.ApprovedBy != cor.Rejected || got.Approved() ||
		!reflect.DeepEqual(got.Path, []string{"TeamLead", "Manager", "Director"}) {
		t.Fatalf("got %+v, %v", got, err)
	}
}

func TestNegativeAmountIsAnError(t *testing.T) {
	if _, err := cor.Approve(cor.DefaultChain(), -1); !errors.Is(err, cor.ErrNegativeAmount) {
		t.Fatalf("err = %v", err)
	}
	if _, err := cor.Approve(cor.NewDirector(), -500); !errors.Is(err, cor.ErrNegativeAmount) {
		t.Fatalf("err = %v", err)
	}
}

func TestWalkCanStartInTheMiddle(t *testing.T) {
	head := cor.NewTeamLead()
	manager := head.SetNext(cor.NewManager())
	manager.SetNext(cor.NewDirector())
	got, _ := cor.Approve(manager, 50)
	if !reflect.DeepEqual(got.Path, []string{"Manager"}) {
		t.Fatalf("path = %v", got.Path)
	}
}

func TestSingleHandlerRejectsAboveItsLimit(t *testing.T) {
	got, _ := cor.Approve(cor.NewTeamLead(), 100_001)
	if got.ApprovedBy != cor.Rejected || !reflect.DeepEqual(got.Path, []string{"TeamLead"}) {
		t.Fatalf("got %+v", got)
	}
}

func TestSetNextReturnsTheSuccessor(t *testing.T) {
	director := cor.NewDirector()
	if got := cor.NewTeamLead().SetNext(cor.NewManager()).SetNext(director); got != cor.Approver(director) {
		t.Fatalf("SetNext returned %v", got)
	}
}

// frozenManager overrides CanApprove on the outer type: Approve dispatches
// through the interface, so the override is honoured.
type frozenManager struct{ *cor.Manager }

func (frozenManager) CanApprove(int64) bool { return false }

func TestOneHandlerCanOverrideItsRule(t *testing.T) {
	head := cor.NewTeamLead()
	head.SetNext(frozenManager{cor.NewManager()}).SetNext(cor.NewDirector())
	got, _ := cor.Approve(head, 200_000)
	if got.ApprovedBy != "Director" {
		t.Fatalf("approved by %s", got.ApprovedBy)
	}
}

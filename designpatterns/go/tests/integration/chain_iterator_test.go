//go:build integration

// Integration tests: chain iterator.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"reflect"
	"testing"

	cor "tutorials/designpatterns/behavioral/chainofresponsibility"
	"tutorials/designpatterns/behavioral/iterator"
)

// handlersOf follows NextHandler links into a slice, so the iterator
// lesson's iterators can walk the chain.
func handlersOf(head cor.Approver) []cor.Approver {
	var out []cor.Approver
	for h := head; h != nil; h = h.NextHandler() {
		out = append(out, h)
	}
	return out
}

func TestFilterIteratorFindsTheSameApproverAsTheChain(t *testing.T) {
	for _, amount := range []int64{0, 99_999, 100_000, 100_001, 499_999, 500_001, 2_000_000, 2_000_001} {
		head := cor.DefaultChain()
		capable := iterator.NewFilterIterator[cor.Approver](iterator.NewForwardIterator(handlersOf(head)),
			func(h cor.Approver) bool { return h.CanApprove(amount) })
		want := cor.Rejected
		if capable.HasNext() {
			h, _ := capable.Next()
			want = h.Name()
		}
		if got, _ := cor.Approve(head, amount); got.ApprovedBy != want {
			t.Errorf("%d: chain says %s, iterator says %s", amount, got.ApprovedBy, want)
		}
	}
}

func TestForwardIteratorReproducesThePathTheChainWalked(t *testing.T) {
	head := cor.DefaultChain()
	const amount = 300_000
	var walked []string
	it := iterator.NewForwardIterator(handlersOf(head))
	for it.HasNext() {
		h, _ := it.Next()
		walked = append(walked, h.Name())
		if h.CanApprove(amount) {
			break
		}
	}
	if got, _ := cor.Approve(head, amount); !reflect.DeepEqual(walked, got.Path) {
		t.Fatalf("walked %v, chain path %v", walked, got.Path)
	}
}

func TestAuditReportListsWhoMaySignEachClaim(t *testing.T) {
	head := cor.DefaultChain()
	report := map[int64][]string{}
	claims := iterator.NewForwardIterator([]int64{50_000, 750_000, 3_000_000})
	for claims.HasNext() {
		amount, _ := claims.Next()
		signers := iterator.NewFilterIterator[cor.Approver](iterator.NewForwardIterator(handlersOf(head)),
			func(h cor.Approver) bool { return h.CanApprove(amount) })
		names := []string{}
		for _, h := range iterator.Collect[cor.Approver](signers) {
			names = append(names, h.Name())
		}
		report[amount] = names
	}
	want := map[int64][]string{
		50_000:    {"TeamLead", "Manager", "Director"},
		750_000:   {"Director"},
		3_000_000: {},
	}
	if !reflect.DeepEqual(report, want) {
		t.Fatalf("report %v", report)
	}
}

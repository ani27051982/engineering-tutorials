// Unit tests for eventsourcing.go in the eventsourcing package.
//
// Author: Animesh Kumar Dubey

package eventsourcing_test

import (
	"errors"
	"reflect"
	"testing"

	es "tutorials/designpatterns/microservices/eventsourcing"
)

func setup() (*es.EventStore, *es.AccountService) {
	s := es.NewEventStore()
	return s, es.NewAccountService(s)
}

func TestStoreVersionsStreamsAndPositionsGlobally(t *testing.T) {
	s := es.NewEventStore()
	if s.Version("a") != 0 {
		t.Fatal("unknown stream has a version")
	}
	if v, err := s.Append("a", 0, []any{es.AccountOpened{Owner: "ann"}, es.MoneyDeposited{AmountCents: 5}}); err != nil || v != 2 {
		t.Fatalf("append = %d, %v", v, err)
	}
	s.Append("b", 0, []any{es.AccountOpened{Owner: "bob"}})
	stream := s.ReadStream("a")
	if stream[1].Version != 2 || stream[1].Position != 2 || stream[1].Type() != "MoneyDeposited" {
		t.Fatalf("stream = %+v", stream)
	}
	all := s.ReadAll(2)
	if len(all) != 1 || all[0].StreamID != "b" || all[0].Position != 3 {
		t.Fatalf("ReadAll = %+v", all)
	}
	if len(s.ReadStream("nope")) != 0 || len(s.ReadAll(9)) != 0 {
		t.Fatal("expected empty reads")
	}
	if _, err := s.Append("a", 2, nil); !errors.Is(err, es.ErrEmptyAppend) {
		t.Fatalf("empty append: %v", err)
	}
}

func TestAppendWithWrongExpectedVersionConflicts(t *testing.T) {
	s := es.NewEventStore()
	s.Append("a", 0, []any{es.AccountOpened{Owner: "ann"}})
	_, err := s.Append("a", 0, []any{es.MoneyDeposited{AmountCents: 1}})
	var conflict *es.ConcurrencyConflictError
	if !errors.As(err, &conflict) || !errors.Is(err, es.ErrConcurrencyConflict) {
		t.Fatalf("err = %v", err)
	}
	if *conflict != (es.ConcurrencyConflictError{StreamID: "a", Expected: 0, Actual: 1}) || s.Version("a") != 1 {
		t.Fatalf("conflict = %+v", conflict)
	}
}

func TestStateIsRebuiltByReplay(t *testing.T) {
	_, accounts := setup()
	accounts.OpenAccount("a1", "ann")
	accounts.Deposit("a1", 5000)
	accounts.Withdraw("a1", 1200)
	want := es.BankAccount{AccountID: "a1", Owner: "ann", BalanceCents: 3800, IsOpen: true, Version: 3}
	if got := accounts.Load("a1"); got != want {
		t.Fatalf("state = %+v", got)
	}
	if b, _ := accounts.Balance("a1"); b != 3800 {
		t.Fatalf("balance = %d", b)
	}
	if h := accounts.History("a1"); !reflect.DeepEqual(h, []string{"AccountOpened", "MoneyDeposited", "MoneyWithdrawn"}) {
		t.Fatalf("history = %v", h)
	}
}

func TestCommandsReturnTheNewVersion(t *testing.T) {
	_, accounts := setup()
	steps := []func() (int, error){
		func() (int, error) { return accounts.OpenAccount("a1", "ann") },
		func() (int, error) { return accounts.Deposit("a1", 10) },
		func() (int, error) { return accounts.Withdraw("a1", 10) },
		func() (int, error) { return accounts.CloseAccount("a1") },
	}
	for i, step := range steps {
		if v, err := step(); err != nil || v != i+1 {
			t.Fatalf("step %d = %d, %v", i, v, err)
		}
	}
}

func TestNoOverdraftButWholeBalanceIsFine(t *testing.T) {
	_, accounts := setup()
	accounts.OpenAccount("a1", "ann")
	accounts.Deposit("a1", 1000)
	if _, err := accounts.Withdraw("a1", 1001); !errors.Is(err, es.ErrInsufficientFunds) || !errors.Is(err, es.ErrAccount) {
		t.Fatalf("err = %v", err)
	}
	if _, err := accounts.Withdraw("a1", 1000); err != nil {
		t.Fatal(err)
	}
}

func TestAmountMustBePositive(t *testing.T) {
	_, accounts := setup()
	accounts.OpenAccount("a1", "ann")
	for _, amount := range []int{0, -5} {
		if _, err := accounts.Deposit("a1", amount); !errors.Is(err, es.ErrInvalidAmount) {
			t.Fatalf("deposit %d: %v", amount, err)
		}
		if _, err := accounts.Withdraw("a1", amount); !errors.Is(err, es.ErrInvalidAmount) {
			t.Fatalf("withdraw %d: %v", amount, err)
		}
	}
}

func TestUnknownAccount(t *testing.T) {
	_, accounts := setup()
	if _, err := accounts.Deposit("ghost", 1); !errors.Is(err, es.ErrUnknownAccount) {
		t.Fatalf("deposit: %v", err)
	}
	if _, err := accounts.Balance("ghost"); !errors.Is(err, es.ErrUnknownAccount) {
		t.Fatalf("balance: %v", err)
	}
	if h := accounts.History("ghost"); len(h) != 0 {
		t.Fatalf("history = %v", h)
	}
}

func TestClosedAccountRejectsEverything(t *testing.T) {
	_, accounts := setup()
	accounts.OpenAccount("a1", "ann")
	accounts.Deposit("a1", 1)
	if _, err := accounts.CloseAccount("a1"); !errors.Is(err, es.ErrNonZeroBalance) {
		t.Fatalf("close with balance: %v", err)
	}
	accounts.Withdraw("a1", 1)
	if _, err := accounts.CloseAccount("a1"); err != nil {
		t.Fatal(err)
	}
	if _, err := accounts.Deposit("a1", 1); !errors.Is(err, es.ErrAccountClosed) {
		t.Fatalf("deposit: %v", err)
	}
	if _, err := accounts.CloseAccount("a1"); !errors.Is(err, es.ErrAccountClosed) {
		t.Fatalf("close twice: %v", err)
	}
	if _, err := accounts.OpenAccount("a1", "bob"); !errors.Is(err, es.ErrAccountExists) {
		t.Fatalf("reopen: %v", err)
	}
}

func TestDecisionsDoNotChangeState(t *testing.T) {
	s, accounts := setup()
	accounts.OpenAccount("a1", "ann")
	a := accounts.Load("a1")
	events, err := a.Deposit(5)
	if err != nil || !reflect.DeepEqual(events, []any{es.MoneyDeposited{AmountCents: 5}}) {
		t.Fatalf("events = %v, %v", events, err)
	}
	if a.BalanceCents != 0 || s.Version("a1") != 1 {
		t.Fatal("decision changed state")
	}
}

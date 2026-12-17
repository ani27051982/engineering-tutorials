//go:build regression

// Regression tests: microservices data bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regressions for the microservices data patterns. Each test name says
// which bug it guards against.

import (
	"errors"
	"strconv"
	"testing"

	"tutorials/designpatterns/microservices/cqrs"
	dps "tutorials/designpatterns/microservices/databaseperservice"
	dlq "tutorials/designpatterns/microservices/deadletterqueue"
	es "tutorials/designpatterns/microservices/eventsourcing"
	ic "tutorials/designpatterns/microservices/idempotentconsumer"
)

// Bug: an order service reading the customer table re-implements the credit
// rule as "amount <= limit", so two 60.00 orders on a 100.00 limit pass.
func TestRegressionSharedTableCreditCheckIgnoresExistingReservations(t *testing.T) {
	db := dps.NewSharedDatabase()
	db.Customers["c1"] = &dps.SharedCustomerRow{CreditLimitCents: 10000}
	shared := dps.NewSharedDatabaseOrderService(db)
	shared.PlaceOrder("o1", "c1", 6000)
	shared.PlaceOrder("o2", "c1", 6000)
	if !db.OverCommitted("c1") {
		t.Fatal("the anti-pattern should over-commit")
	}
	customers := dps.NewCustomerService()
	customers.RegisterCustomer("c1", 10000)
	orders := dps.NewOrderService(customers)
	orders.PlaceOrder("o1", "c1", 6000)
	if _, err := orders.PlaceOrder("o2", "c1", 6000); !errors.Is(err, dps.ErrCreditLimitExceeded) {
		t.Fatalf("err = %v", err)
	}
	if got, _ := customers.AvailableCredit("c1"); got != 4000 {
		t.Fatalf("available = %d", got)
	}
}

// Bug: storing the order before asking for credit leaves a PLACED order
// without credit behind it.
func TestRegressionRejectedCreditReservationLeavesNoOrderBehind(t *testing.T) {
	customers := dps.NewCustomerService()
	customers.RegisterCustomer("c1", 100)
	orders := dps.NewOrderService(customers)
	orders.PlaceOrder("o1", "c1", 101)
	if _, ok := orders.GetOrder("o1"); ok {
		t.Fatal("order stored without credit")
	}
}

// Bug: a retried release (after a timeout) gives the customer extra credit.
func TestRegressionReleasingCreditTwiceDoesNotFreeItTwice(t *testing.T) {
	customers := dps.NewCustomerService()
	customers.RegisterCustomer("c1", 1000)
	customers.ReserveCredit("c1", "o1", 400)
	customers.ReserveCredit("c1", "o2", 600)
	first, _ := customers.ReleaseCredit("c1", "o1")
	second, _ := customers.ReleaseCredit("c1", "o1")
	if got, _ := customers.AvailableCredit("c1"); !first || second || got != 400 {
		t.Fatalf("first=%v second=%v available=%d", first, second, got)
	}
}

// Bug: a projector that replays from the start instead of its checkpoint.
func TestRegressionProjectingTwiceDoesNotApplyAnEventTwice(t *testing.T) {
	w, v := cqrs.NewCatalogWriteModel(), cqrs.NewProductListView()
	p := cqrs.NewCatalogProjector(w, v)
	w.CreateProduct("p1", "Mug", "kitchen", 1200)
	w.AdjustStock("p1", 1)
	if a, b := p.Project(), p.Project(); a != 2 || b != 0 || v.Checkpoint() != 2 || len(v.ListCategory("kitchen")) != 1 {
		t.Fatalf("first=%d second=%d checkpoint=%d", a, b, v.Checkpoint())
	}
}

// Bug: appending the event before validating, so the read side shows a
// refused change.
func TestRegressionRejectedCommandRecordsNoEvent(t *testing.T) {
	w := cqrs.NewCatalogWriteModel()
	w.CreateProduct("p1", "Mug", "kitchen", 1200)
	if err := w.AdjustStock("p1", -1); !errors.Is(err, cqrs.ErrCommandRejected) || w.LastPosition() != 1 {
		t.Fatalf("err=%v last=%d", err, w.LastPosition())
	}
}

// Bug: appending without the expected version lets two concurrent
// withdrawals both pass the balance check.
func TestRegressionStaleWriterCannotOverdrawWithAnOutdatedBalance(t *testing.T) {
	store := es.NewEventStore()
	accounts := es.NewAccountService(store)
	accounts.OpenAccount("a1", "ann")
	accounts.Deposit("a1", 1000)
	first, second := accounts.Load("a1"), accounts.Load("a1")
	e1, _ := first.Withdraw(1000)
	if _, err := store.Append("a1", first.Version, e1); err != nil {
		t.Fatal(err)
	}
	e2, _ := second.Withdraw(1000)
	_, err := store.Append("a1", second.Version, e2)
	var conflict *es.ConcurrencyConflictError
	if !errors.As(err, &conflict) || conflict.Expected != 2 || conflict.Actual != 3 {
		t.Fatalf("err = %v", err)
	}
	if b, _ := accounts.Balance("a1"); b != 0 {
		t.Fatalf("balance = %d", b)
	}
}

// Bug: writing events one by one and failing half-way through a batch.
func TestRegressionConflictingAppendWritesNoneOfItsEvents(t *testing.T) {
	store := es.NewEventStore()
	store.Append("s", 0, []any{es.MoneyDeposited{AmountCents: 1}})
	if _, err := store.Append("s", 0, []any{es.MoneyDeposited{AmountCents: 2}, es.MoneyWithdrawn{AmountCents: 1}}); err == nil {
		t.Fatal("expected a conflict")
	}
	if store.Version("s") != 1 || len(store.ReadAll(0)) != 1 {
		t.Fatal("partial batch written")
	}
}

// flakyBilling fails its first call after writing.
func flakyBilling() ic.Handler {
	calls := 0
	return func(m ic.Message, tx *ic.ConsumerTransaction) error {
		calls++
		n, _ := strconv.Atoi(m.Body)
		tx.Put("acct", tx.Get("acct")+n)
		if calls == 1 {
			return errors.New("database timeout")
		}
		return nil
	}
}

// Bug: the id is recorded first; the effect fails; the redelivery is
// skipped and the charge is lost.
func TestRegressionRecordingTheIDBeforeTheEffectLosesTheEffect(t *testing.T) {
	buggy := ic.NewRecordFirstConsumer(flakyBilling())
	buggy.Handle(ic.Message{MessageID: "m1", Body: "500"})
	if ok, _ := buggy.Handle(ic.Message{MessageID: "m1", Body: "500"}); ok || buggy.Value("acct") != 0 {
		t.Fatal("the buggy consumer should lose the charge")
	}
	fixed, _ := ic.New(flakyBilling(), func() int64 { return 0 }, 60000)
	if _, err := fixed.Handle(ic.Message{MessageID: "m1", Body: "500"}); err == nil {
		t.Fatal("expected the first delivery to fail")
	}
	if ok, _ := fixed.Handle(ic.Message{MessageID: "m1", Body: "500"}); !ok || fixed.Value("acct") != 500 {
		t.Fatal("the redelivery must be charged")
	}
}

// Bug: applying writes as the handler makes them, so a failure leaves half
// an effect.
func TestRegressionFailedHandlerWritesDoNotLeakIntoState(t *testing.T) {
	c, _ := ic.New(func(_ ic.Message, tx *ic.ConsumerTransaction) error {
		tx.Put("a", 1)
		return errors.New("second write failed")
	}, func() int64 { return 0 }, 1000)
	c.Handle(ic.Message{MessageID: "m1"})
	if c.Value("a") != 0 || c.Remembered() != 0 {
		t.Fatal("failed handler leaked")
	}
}

// Bug: retrying the head message in place, so one poison message stalls
// the queue.
func TestRegressionPoisonMessageDoesNotBlockTheMessagesBehindIt(t *testing.T) {
	q, d := dlq.NewWorkQueue(), dlq.NewDeadLetterQueue()
	q.Publish("bad", "poison")
	q.Publish("good", "ok")
	c, _ := dlq.NewRetryingConsumer(q, d, func(m dlq.QueueMessage) error {
		if m.Body == "poison" {
			return errors.New("unparseable")
		}
		return nil
	}, 5)
	first, _ := c.ProcessNext()
	second, _ := c.ProcessNext()
	if first.Outcome != dlq.Retried || second != (dlq.Delivery{MessageID: "good", Outcome: dlq.Acked, Attempt: 1}) {
		t.Fatalf("first=%+v second=%+v", first, second)
	}
}

// Bug: redriving with the old attempt count, so the message dies again on
// its first new try.
func TestRegressionRedriveResetsTheAttemptCount(t *testing.T) {
	q, d := dlq.NewWorkQueue(), dlq.NewDeadLetterQueue()
	q.Publish("m1", "x")
	c, _ := dlq.NewRetryingConsumer(q, d, func(dlq.QueueMessage) error { return errors.New("bug") }, 2)
	c.Drain()
	d.Redrive(q)
	if got, _ := c.ProcessNext(); got.Outcome != dlq.Retried || got.Attempt != 1 {
		t.Fatalf("delivery = %+v", got)
	}
}

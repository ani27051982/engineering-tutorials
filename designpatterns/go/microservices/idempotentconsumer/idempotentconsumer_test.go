// Unit tests for idempotentconsumer.go in the idempotentconsumer package.
//
// Author: Animesh Kumar Dubey

package idempotentconsumer_test

import (
	"errors"
	"strconv"
	"strings"
	"testing"

	ic "tutorials/designpatterns/microservices/idempotentconsumer"
)

// credit handles bodies "<account>:<amount>".
func credit(m ic.Message, tx *ic.ConsumerTransaction) error {
	account, amount, _ := strings.Cut(m.Body, ":")
	n, err := strconv.Atoi(amount)
	if err != nil {
		return err
	}
	tx.Put(account, tx.Get(account)+n)
	return nil
}

func newConsumer(t *testing.T, h ic.Handler, now *int64, retention int64) *ic.IdempotentMessageConsumer {
	t.Helper()
	c, err := ic.New(h, func() int64 { return *now }, retention)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func TestDuplicateIsSkipped(t *testing.T) {
	var now int64
	c := newConsumer(t, credit, &now, 1000)
	if ok, _ := c.Handle(ic.Message{MessageID: "m1", Body: "a:500"}); !ok {
		t.Fatal("first delivery skipped")
	}
	if ok, _ := c.Handle(ic.Message{MessageID: "m1", Body: "a:500"}); ok {
		t.Fatal("duplicate processed")
	}
	if c.Value("a") != 500 || c.Duplicates() != 1 || c.Remembered() != 1 {
		t.Fatalf("value=%d dupes=%d remembered=%d", c.Value("a"), c.Duplicates(), c.Remembered())
	}
}

func TestTransactionReadsItsOwnWrites(t *testing.T) {
	var now int64
	c := newConsumer(t, func(_ ic.Message, tx *ic.ConsumerTransaction) error {
		tx.Put("a", tx.Get("a")+1)
		tx.Put("a", tx.Get("a")+1)
		return nil
	}, &now, 1000)
	c.Handle(ic.Message{MessageID: "m1"})
	if c.Value("a") != 2 || c.Value("missing") != 0 {
		t.Fatalf("a = %d", c.Value("a"))
	}
}

func TestFailureRollsBackAndDoesNotRecordTheID(t *testing.T) {
	var now int64
	boom := errors.New("boom")
	fail := true
	c := newConsumer(t, func(m ic.Message, tx *ic.ConsumerTransaction) error {
		credit(m, tx)
		if fail {
			return boom
		}
		return nil
	}, &now, 1000)
	if _, err := c.Handle(ic.Message{MessageID: "m1", Body: "a:5"}); !errors.Is(err, boom) {
		t.Fatalf("err = %v", err)
	}
	if c.Value("a") != 0 || c.Remembered() != 0 {
		t.Fatal("failed handler left state behind")
	}
	fail = false
	if ok, err := c.Handle(ic.Message{MessageID: "m1", Body: "a:5"}); !ok || err != nil || c.Value("a") != 5 {
		t.Fatalf("redelivery: %v %v", ok, err)
	}
}

func TestIDsExpireExactlyAtTheRetentionWindow(t *testing.T) {
	var now int64
	c := newConsumer(t, credit, &now, 1000)
	c.Handle(ic.Message{MessageID: "m1", Body: "a:1"})
	now = 999
	if ok, _ := c.Handle(ic.Message{MessageID: "m1", Body: "a:1"}); ok {
		t.Fatal("processed inside the window")
	}
	now = 1000
	if c.Remembered() != 0 {
		t.Fatal("not forgotten at the window")
	}
	if ok, _ := c.Handle(ic.Message{MessageID: "m1", Body: "a:1"}); !ok || c.Value("a") != 2 {
		t.Fatal("not processed after the window")
	}
}

func TestExpiryKeepsFreshIDsAndDuplicatesDoNotRefresh(t *testing.T) {
	var now int64
	c := newConsumer(t, credit, &now, 100)
	c.Handle(ic.Message{MessageID: "m1", Body: "a:1"})
	now = 50
	c.Handle(ic.Message{MessageID: "m2", Body: "a:1"})
	c.Handle(ic.Message{MessageID: "m1", Body: "a:1"}) // duplicate at 50: must not refresh m1
	now = 100
	if c.Remembered() != 1 {
		t.Fatalf("remembered = %d", c.Remembered())
	}
}

func TestRetentionMustBePositive(t *testing.T) {
	for _, r := range []int64{0, -1} {
		if _, err := ic.New(credit, func() int64 { return 0 }, r); !errors.Is(err, ic.ErrInvalidRetention) {
			t.Fatalf("retention %d: %v", r, err)
		}
	}
}

func TestRecordFirstConsumerLosesTheEffect(t *testing.T) {
	fail := true
	c := ic.NewRecordFirstConsumer(func(m ic.Message, tx *ic.ConsumerTransaction) error {
		if fail {
			return errors.New("boom")
		}
		return credit(m, tx)
	})
	if _, err := c.Handle(ic.Message{MessageID: "m1", Body: "a:5"}); err == nil {
		t.Fatal("expected error")
	}
	fail = false
	if ok, _ := c.Handle(ic.Message{MessageID: "m1", Body: "a:5"}); ok || c.Value("a") != 0 {
		t.Fatal("the buggy consumer should skip the redelivery")
	}
}

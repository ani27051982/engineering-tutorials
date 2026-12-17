// Unit tests for deadletterqueue.go in the deadletterqueue package.
//
// Author: Animesh Kumar Dubey

package deadletterqueue_test

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	dlq "tutorials/designpatterns/microservices/deadletterqueue"
)

func poison(m dlq.QueueMessage) error {
	if strings.HasPrefix(m.Body, "poison") {
		return errors.New("cannot process " + m.Body)
	}
	return nil
}

func setup(t *testing.T, h func(dlq.QueueMessage) error, maxAttempts int) (*dlq.WorkQueue, *dlq.DeadLetterQueue, *dlq.RetryingConsumer) {
	t.Helper()
	q, d := dlq.NewWorkQueue(), dlq.NewDeadLetterQueue()
	c, err := dlq.NewRetryingConsumer(q, d, h, maxAttempts)
	if err != nil {
		t.Fatal(err)
	}
	return q, d, c
}

func TestSuccessIsAcked(t *testing.T) {
	q, _, c := setup(t, poison, 3)
	q.Publish("m1", "hello")
	if d, ok := c.ProcessNext(); !ok || d != (dlq.Delivery{MessageID: "m1", Outcome: dlq.Acked, Attempt: 1}) {
		t.Fatalf("delivery = %+v", d)
	}
	if _, ok := c.ProcessNext(); ok {
		t.Fatal("empty queue delivered")
	}
	if !reflect.DeepEqual(c.Acked(), []string{"m1"}) {
		t.Fatalf("acked = %v", c.Acked())
	}
}

func TestPoisonIsRetriedThenDeadLetteredWithReason(t *testing.T) {
	q, d, c := setup(t, poison, 3)
	q.Publish("m1", "poison")
	want := []dlq.Delivery{{"m1", dlq.Retried, 1}, {"m1", dlq.Retried, 2}, {"m1", dlq.DeadLettered, 3}}
	if got := c.Drain(); !reflect.DeepEqual(got, want) {
		t.Fatalf("deliveries = %+v", got)
	}
	if got := d.Entries(); !reflect.DeepEqual(got, []dlq.DeadLetter{{"m1", "poison", "cannot process poison", 3}}) {
		t.Fatalf("dead letters = %+v", got)
	}
}

func TestRetryGoesToTheTail(t *testing.T) {
	q, _, c := setup(t, poison, 3)
	q.Publish("bad", "poison")
	q.Publish("m2", "a")
	q.Publish("m3", "b")
	var ids []string
	for _, d := range c.Drain() {
		ids = append(ids, d.MessageID)
	}
	if !reflect.DeepEqual(ids, []string{"bad", "m2", "m3", "bad", "bad"}) {
		t.Fatalf("order = %v", ids)
	}
}

func TestHandlerSeesTheCurrentAttempt(t *testing.T) {
	var seen []int
	q, _, c := setup(t, func(m dlq.QueueMessage) error {
		seen = append(seen, m.Attempts)
		if m.Attempts < 2 {
			return errors.New("not yet")
		}
		return nil
	}, 3)
	q.Publish("m1", "x")
	c.Drain()
	if !reflect.DeepEqual(seen, []int{1, 2}) {
		t.Fatalf("seen = %v", seen)
	}
}

func TestRedriveReturnsMessagesWithAFreshBudget(t *testing.T) {
	fixed := false
	q, d, c := setup(t, func(m dlq.QueueMessage) error {
		if fixed {
			return nil
		}
		return poison(m)
	}, 2)
	q.Publish("m1", "poison-a")
	q.Publish("m2", "poison-b")
	c.Drain()
	fixed = true
	if n := d.Redrive(q); n != 2 || d.Size() != 0 || q.Depth() != 2 {
		t.Fatalf("redrive = %d size=%d depth=%d", n, d.Size(), q.Depth())
	}
	want := []dlq.Delivery{{"m1", dlq.Acked, 1}, {"m2", dlq.Acked, 1}}
	if got := c.Drain(); !reflect.DeepEqual(got, want) {
		t.Fatalf("after redrive = %+v", got)
	}
	if d.Redrive(q) != 0 {
		t.Fatal("empty redrive moved something")
	}
}

func TestDuplicatePublishIsDeliveredTwiceAndOneAttemptMeansNoRetry(t *testing.T) {
	q, d, c := setup(t, poison, 1)
	q.Publish("m1", "x")
	q.Publish("m1", "x")
	q.Publish("p", "poison")
	got := c.Drain()
	if len(got) != 3 || got[2].Outcome != dlq.DeadLettered || d.Size() != 1 {
		t.Fatalf("deliveries = %+v", got)
	}
}

func TestMaxAttemptsMustBeAtLeastOne(t *testing.T) {
	for _, n := range []int{0, -1} {
		if _, err := dlq.NewRetryingConsumer(dlq.NewWorkQueue(), dlq.NewDeadLetterQueue(), poison, n); !errors.Is(err, dlq.ErrInvalidMaxAttempts) {
			t.Fatalf("%d: %v", n, err)
		}
	}
}

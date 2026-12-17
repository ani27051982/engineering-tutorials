// Unit tests for pubsub.go in the pubsub package.
//
// Author: Animesh Kumar Dubey

package pubsub_test

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/pubsub"
)

type clock struct{ t time.Time }

func (c *clock) Now() time.Time          { return c.t }
func (c *clock) Advance(d time.Duration) { c.t = c.t.Add(d) }

func newBroker(t *testing.T) (*pubsub.Broker, *clock) {
	t.Helper()
	c := &clock{t: time.UnixMilli(0)}
	b, err := pubsub.NewBroker(time.Second, c.Now)
	if err != nil {
		t.Fatal(err)
	}
	return b, c
}

// must unwraps a (value, error) result. Go only spreads a multi-value call
// when it is the sole argument, so the test cannot pass t here; a panic still
// fails the test with the error and its stack.
func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}

func TestTopicMatches(t *testing.T) {
	cases := []struct {
		pattern, topic string
		want           bool
	}{
		{"orders.created", "orders.created", true},
		{"orders.*", "orders.created", true},
		{"*.created", "orders.created", true},
		{"orders.*", "orders", false},
		{"orders.*", "orders.created.eu", false},
		{"orders.*.eu", "orders.created.eu", true},
		{"orders.created", "orders.cancelled", false},
	}
	for _, c := range cases {
		if got := pubsub.TopicMatches(c.pattern, c.topic); got != c.want {
			t.Errorf("TopicMatches(%q, %q) = %v", c.pattern, c.topic, got)
		}
	}
}

func TestEachSubscriptionGetsItsOwnCopy(t *testing.T) {
	b, _ := newBroker(t)
	_ = b.Subscribe("billing", "orders.created")
	_ = b.Subscribe("email", "orders.*")
	_ = b.Subscribe("other", "users.*")
	id := must(b.Publish("orders.created", "o-1"))
	for _, s := range []string{"billing", "email"} {
		got := must(b.Poll(s, 10))
		if !reflect.DeepEqual(got, []pubsub.Message{{ID: id, Topic: "orders.created", Payload: "o-1", Attempt: 1}}) {
			t.Errorf("%s got %+v", s, got)
		}
	}
	if n := must(b.PendingCount("other")); n != 0 {
		t.Errorf("other has %d", n)
	}
}

func TestMessageWithoutSubscribersIsDropped(t *testing.T) {
	b, _ := newBroker(t)
	_ = must(b.Publish("orders.created", "lost"))
	_ = b.Subscribe("late", "orders.*")
	if got := must(b.Poll("late", 10)); len(got) != 0 {
		t.Fatalf("got %+v", got)
	}
}

func TestUnackedMessageComesBackAfterTheVisibilityTimeout(t *testing.T) {
	b, c := newBroker(t)
	_ = b.Subscribe("s", "t")
	_ = must(b.Publish("t", "x"))
	_ = must(b.Poll("s", 1))
	c.Advance(999 * time.Millisecond)
	if got := must(b.Poll("s", 1)); len(got) != 0 {
		t.Fatalf("visible too early: %+v", got)
	}
	c.Advance(time.Millisecond)
	got := must(b.Poll("s", 1))
	if len(got) != 1 || got[0].Attempt != 2 {
		t.Fatalf("got %+v", got)
	}
}

func TestAckOnlyForDeliveredMessages(t *testing.T) {
	b, _ := newBroker(t)
	_ = b.Subscribe("s", "t")
	id := must(b.Publish("t", "x"))
	if ok := must(b.Ack("s", id)); ok {
		t.Fatal("ack before delivery must be false")
	}
	_ = must(b.Poll("s", 1))
	if ok := must(b.Ack("s", id)); !ok {
		t.Fatal("ack after delivery must be true")
	}
	if ok := must(b.Ack("s", id)); ok {
		t.Fatal("second ack must be false")
	}
	if n := must(b.PendingCount("s")); n != 0 {
		t.Fatalf("pending %d", n)
	}
}

func TestLateAckAfterRedeliveryIsAcceptedOnce(t *testing.T) {
	b, c := newBroker(t)
	_ = b.Subscribe("s", "t")
	id := must(b.Publish("t", "x"))
	_ = must(b.Poll("s", 1))
	c.Advance(time.Second)
	_ = must(b.Poll("s", 1))
	if !must(b.Ack("s", id)) || must(b.Ack("s", id)) {
		t.Fatal("want true then false")
	}
}

func TestPollTakesOldestFirstAndRespectsMax(t *testing.T) {
	b, _ := newBroker(t)
	_ = b.Subscribe("s", "t")
	for _, p := range []string{"a", "b", "c"} {
		_ = must(b.Publish("t", p))
	}
	first := must(b.Poll("s", 2))
	second := must(b.Poll("s", 2))
	if len(first) != 2 || first[0].Payload != "a" || first[1].Payload != "b" || len(second) != 1 || second[0].Payload != "c" {
		t.Fatalf("got %+v %+v", first, second)
	}
}

func TestInvalidPatternsAndTopicsAreRejected(t *testing.T) {
	b, _ := newBroker(t)
	for i, bad := range []string{"", "orders.", ".orders", "orders..x", "orders.cr*", "**"} {
		if err := b.Subscribe("s"+string(rune('a'+i)), bad); !errors.Is(err, pubsub.ErrInvalidTopic) {
			t.Errorf("pattern %q: %v", bad, err)
		}
	}
	for _, bad := range []string{"", "orders.*", "orders..x"} {
		if _, err := b.Publish(bad, "x"); !errors.Is(err, pubsub.ErrInvalidTopic) {
			t.Errorf("topic %q: %v", bad, err)
		}
	}
}

func TestSubscriptionErrors(t *testing.T) {
	b, _ := newBroker(t)
	_ = b.Subscribe("s", "t")
	if err := b.Subscribe("s", "u"); !errors.Is(err, pubsub.ErrDuplicateSubscription) {
		t.Errorf("duplicate: %v", err)
	}
	if _, err := b.Poll("nope", 1); !errors.Is(err, pubsub.ErrUnknownSubscription) {
		t.Errorf("poll: %v", err)
	}
	if _, err := b.Ack("nope", "m1"); !errors.Is(err, pubsub.ErrUnknownSubscription) {
		t.Errorf("ack: %v", err)
	}
	if _, err := b.PendingCount("nope"); !errors.Is(err, pubsub.ErrUnknownSubscription) {
		t.Errorf("pending: %v", err)
	}
	if _, err := b.Poll("s", 0); !errors.Is(err, pubsub.ErrInvalidArgument) {
		t.Errorf("max 0: %v", err)
	}
	if !b.Unsubscribe("s") || b.Unsubscribe("s") {
		t.Error("unsubscribe want true then false")
	}
}

func TestVisibilityTimeoutMustBePositive(t *testing.T) {
	if _, err := pubsub.NewBroker(0, time.Now); !errors.Is(err, pubsub.ErrInvalidArgument) {
		t.Fatalf("got %v", err)
	}
}

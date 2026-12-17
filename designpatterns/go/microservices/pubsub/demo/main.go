// Command demo runs the Publish-Subscribe lesson and prints each step.
//
// Each subscription has its own queue and a topic pattern where "*" matches
// exactly one segment. A polled message stays in the queue, invisible, until
// it is acked; if the consumer never acks it, it becomes visible again after
// the visibility timeout and is redelivered with a higher attempt number. A
// manual clock stands in for real time.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/pubsub/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/pubsub"
)

func main() {
	fmt.Println("== Pub/sub ==")
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	broker, _ := pubsub.NewBroker(30*time.Second, func() time.Time { return now })

	_ = broker.Subscribe("billing", "order.paid")
	_ = broker.Subscribe("analytics", "order.*")
	_ = broker.Subscribe("audit", "*.*")

	for _, ev := range [][2]string{{"order.paid", "#42"}, {"order.shipped", "#42"}, {"user.signed_up", "ada"}} {
		id, _ := broker.Publish(ev[0], ev[1])
		fmt.Printf("Publish(%s, %s) -> %s\n", ev[0], ev[1], id)
	}
	for _, name := range []string{"billing", "analytics", "audit"} {
		n, _ := broker.PendingCount(name)
		fmt.Printf("PendingCount(%s) -> %d\n", name, n)
	}
	// "*" is one segment only, so order.* does not match order.paid.eu.
	fmt.Printf("TopicMatches(order.*, order.paid.eu) -> %v\n", pubsub.TopicMatches("order.*", "order.paid.eu"))

	msgs, _ := broker.Poll("analytics", 10)
	fmt.Printf("Poll(analytics) -> %+v\n", msgs)
	ok, _ := broker.Ack("analytics", msgs[0].ID)
	fmt.Printf("Ack(analytics, %s) -> %v; the other message is not acked\n", msgs[0].ID, ok)

	// Edge case: an unacked message is invisible until the timeout passes.
	again, _ := broker.Poll("analytics", 10)
	fmt.Printf("Poll again at once -> %d messages (still in flight)\n", len(again))
	now = now.Add(30 * time.Second)
	again, _ = broker.Poll("analytics", 10)
	fmt.Printf("clock +30s; Poll -> %+v (redelivered)\n", again)

	fmt.Printf("Unsubscribe(audit) -> %v\n", broker.Unsubscribe("audit"))
	if _, err := broker.Poll("audit", 1); err != nil {
		fmt.Printf("Poll(audit) -> error: %v\n", err)
	}
	if _, err := broker.Publish("order..paid", "x"); err != nil {
		fmt.Printf("Publish(order..paid) -> error: %v\n", err)
	}
	if err := broker.Subscribe("billing", "order.*"); err != nil {
		fmt.Printf("Subscribe(billing again) -> error: %v\n", err)
	}
}

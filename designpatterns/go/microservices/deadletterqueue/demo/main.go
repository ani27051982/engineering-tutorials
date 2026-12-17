// Command demo runs the Dead Letter Queue lesson and prints each step.
//
// A failing message is retried by putting it back at the tail of the queue
// (so it does not block the messages behind it); after maxAttempts it moves
// to the dead letter queue with the reason. Once the bug is fixed, Redrive
// puts dead letters back with a fresh attempt count. The demo drains a queue
// with one poison message, inspects the DLQ, redrives it, and shows the
// invalid-config error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/deadletterqueue/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	dlq "tutorials/designpatterns/microservices/deadletterqueue"
)

func main() {
	fmt.Println("== Dead letter queue ==")
	queue := dlq.NewWorkQueue()
	dead := dlq.NewDeadLetterQueue()
	queue.Publish("m1", `{"sku":"PEN"}`)
	queue.Publish("m2", `{"sku":`) // poison: malformed JSON
	queue.Publish("m3", `{"sku":"INK"}`)

	fixed := false
	handler := func(m dlq.QueueMessage) error {
		if m.MessageID == "m2" && !fixed {
			return errors.New("unexpected end of JSON input")
		}
		return nil
	}
	consumer, _ := dlq.NewRetryingConsumer(queue, dead, handler, 3)

	// m3 is processed while m2 is still being retried: no head-of-line blocking.
	for _, d := range consumer.Drain() {
		fmt.Printf("ProcessNext -> %s attempt %d: %s\n", d.MessageID, d.Attempt, d.Outcome)
	}
	fmt.Printf("Acked() -> %v; queue depth %d; DLQ size %d\n", consumer.Acked(), queue.Depth(), dead.Size())
	for _, l := range dead.Entries() {
		fmt.Printf("dead letter -> %s after %d attempts: %s (body %s)\n", l.MessageID, l.Attempts, l.Reason, l.Body)
	}

	// After the fix, redrive: attempts start again from zero.
	fixed = true
	fmt.Printf("Redrive() -> %d message(s) back on the queue\n", dead.Redrive(queue))
	for _, d := range consumer.Drain() {
		fmt.Printf("ProcessNext -> %s attempt %d: %s\n", d.MessageID, d.Attempt, d.Outcome)
	}

	// Edge case: processing an empty queue reports that nothing was there.
	_, ok := consumer.ProcessNext()
	fmt.Printf("ProcessNext on empty queue -> ok %v\n", ok)

	if _, err := dlq.NewRetryingConsumer(queue, dead, handler, 0); err != nil {
		fmt.Printf("NewRetryingConsumer(maxAttempts 0) -> error: %v\n", err)
	}
}

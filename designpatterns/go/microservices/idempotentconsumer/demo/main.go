// Command demo runs the Idempotent Consumer lesson and prints each step.
//
// Brokers deliver at least once, so the same message can arrive twice. The
// consumer records each message id in the same transaction as the effect, so
// a redelivery is recognised and skipped, and a failed handler leaves no trace
// (the retry is processed normally). Ids are forgotten after a retention
// window. The demo also runs the buggy "record first" consumer, which loses a
// payment when the handler fails once. Time is a manual millisecond clock.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/idempotentconsumer/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"strconv"

	ic "tutorials/designpatterns/microservices/idempotentconsumer"
)

func main() {
	fmt.Println("== Idempotent consumer ==")
	var nowMS int64
	failNext := false
	// The handler credits an account; Body is the amount in cents.
	credit := func(m ic.Message, tx *ic.ConsumerTransaction) error {
		amount, _ := strconv.Atoi(m.Body)
		tx.Put("ada", tx.Get("ada")+amount)
		if failNext {
			failNext = false
			return errors.New("database timeout")
		}
		return nil
	}
	c, _ := ic.New(credit, func() int64 { return nowMS }, 60_000)

	deliver := func(id, body string) {
		done, err := c.Handle(ic.Message{MessageID: id, Body: body})
		fmt.Printf("Handle(%s, +%s) -> processed %v, err %v; ada balance %d, duplicates %d\n",
			id, body, done, err, c.Value("ada"), c.Duplicates())
	}
	deliver("m1", "500")
	deliver("m1", "500") // redelivery: skipped, balance unchanged
	failNext = true
	deliver("m2", "300") // fails: the staged write is rolled back, the id is not kept
	deliver("m2", "300") // the broker retries and this time it works

	// Edge case: after the retention window the id is forgotten, so a very
	// late duplicate would be applied again. Size the window to the broker's
	// redelivery horizon.
	fmt.Printf("Remembered() -> %d ids\n", c.Remembered())
	nowMS += 60_000
	fmt.Printf("clock +60s; Remembered() -> %d ids\n", c.Remembered())

	// The bug the lesson warns about: recording the id before the effect.
	failNext = true
	buggy := ic.NewRecordFirstConsumer(credit)
	_, err := buggy.Handle(ic.Message{MessageID: "m2", Body: "300"})
	fmt.Printf("RecordFirstConsumer Handle(m2) -> error: %v; balance %d\n", err, buggy.Value("ada"))
	done, _ := buggy.Handle(ic.Message{MessageID: "m2", Body: "300"})
	fmt.Printf("RecordFirstConsumer retry m2 -> processed %v; balance %d (the payment is lost)\n", done, buggy.Value("ada"))

	if _, err := ic.New(credit, func() int64 { return 0 }, 0); err != nil {
		fmt.Printf("New(retention 0) -> error: %v\n", err)
	}
}

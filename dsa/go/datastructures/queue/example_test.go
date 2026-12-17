// Runnable examples for the queue package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package queue_test

import (
	"fmt"

	"tutorials/dsa/datastructures/queue"
)

// Example serves customers in arrival order.
func Example() {
	q := queue.New[string]()
	q.Enqueue("ana")
	q.Enqueue("bo")
	q.Enqueue("cy")

	for !q.IsEmpty() {
		name, _ := q.Dequeue()
		fmt.Println("serving", name)
	}
	// Output:
	// serving ana
	// serving bo
	// serving cy
}

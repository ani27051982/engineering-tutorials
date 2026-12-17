// Command demo runs the Mediator lesson and prints each step.
//
// Users never hold references to each other: every message goes through the
// ChatRoom, which decides who receives it. The demo broadcasts, sends a
// direct message, prints each inbox, and shows the membership errors (a
// duplicate name, a message to yourself, a user who left).
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/mediator/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/mediator"
)

func main() {
	fmt.Println("== Mediator ==")
	room := mediator.NewChatRoom()
	ada := mediator.NewUser("ada", room)
	bob := mediator.NewUser("bob", room)
	cy := mediator.NewUser("cy", room)
	for _, u := range []*mediator.User{ada, bob, cy} {
		_ = room.Join(u)
	}
	fmt.Printf("Members() -> %v\n", room.Members())

	n, _ := ada.Send("standup in 5")
	fmt.Printf("ada.Send(standup in 5) -> delivered to %d (not back to ada)\n", n)
	_ = bob.SendTo("ada", "running late")
	fmt.Println("bob.SendTo(ada, running late) -> ok")
	for _, u := range []*mediator.User{ada, bob, cy} {
		fmt.Printf("  %s inbox: %q\n", u.Name(), u.Received())
	}

	// Edge case: a lone member's broadcast reaches nobody but is not an error.
	solo := mediator.NewChatRoom()
	dee := mediator.NewUser("dee", solo)
	_ = solo.Join(dee)
	n, err := dee.Send("anyone?")
	fmt.Printf("lone dee.Send -> delivered %d, err %v\n", n, err)

	if err := room.Join(mediator.NewUser("ada", room)); err != nil {
		fmt.Printf("Join(another ada) -> error: %v\n", err)
	}
	if err := ada.SendTo("ada", "note to self"); err != nil {
		fmt.Printf("ada.SendTo(ada) -> error: %v\n", err)
	}
	_ = room.Leave(cy)
	if _, err := cy.Send("bye"); err != nil {
		fmt.Printf("cy left; cy.Send -> error: %v\n", err)
	}
	if err := ada.SendTo("cy", "where did you go?"); err != nil {
		fmt.Printf("ada.SendTo(cy) -> error: %v\n", err)
	}
}

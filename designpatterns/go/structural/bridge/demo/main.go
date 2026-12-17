// Command demo runs the Bridge lesson and prints each step.
//
// Remotes (the abstraction) and devices (the implementation) vary on their
// own: the same BasicRemote drives a Tv and a Radio, and AdvancedRemote adds
// Mute and Tune without any device changing. The demo also shows the
// wrap-around channel buttons, a remote doing nothing while the device is
// off, and the no-such-channel error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/bridge/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/bridge"
)

func main() {
	fmt.Println("== Bridge ==")
	radio := bridge.NewRadio()
	basic := bridge.NewBasicRemote(radio)

	// Edge case: a device that is off ignores every button but power.
	basic.VolumeUp()
	fmt.Printf("VolumeUp while off -> %s\n", radio.Status())

	basic.TogglePower()
	basic.VolumeUp()
	fmt.Printf("TogglePower, VolumeUp -> %s\n", radio.Status())
	basic.ChannelDown() // 1 -> wraps to the last channel
	fmt.Printf("ChannelDown from 1 -> %s (wraps to %d)\n", radio.Status(), radio.ChannelCount())

	// Same abstraction family, different device: no new remote code needed.
	tv := bridge.NewTv()
	adv := bridge.NewAdvancedRemote(tv)
	adv.TogglePower()
	_ = adv.Tune(42)
	adv.VolumeUp() // promoted from the embedded BasicRemote
	fmt.Printf("AdvancedRemote(Tv): TogglePower, Tune(42), VolumeUp -> %s\n", tv.Status())
	adv.Mute()
	fmt.Printf("Mute -> %s\n", tv.Status())

	// Volume is clamped by the device, not by the remote.
	for i := 0; i < 12; i++ {
		adv.VolumeUp()
	}
	fmt.Printf("VolumeUp x12 -> %s (clamped at 100)\n", tv.Status())

	if err := adv.Tune(150); err != nil {
		fmt.Printf("Tune(150) -> error: %v\n", err)
	}
	if err := bridge.NewAdvancedRemote(radio).Tune(9); err != nil {
		fmt.Printf("Radio Tune(9) -> error: %v\n", err)
	}
}

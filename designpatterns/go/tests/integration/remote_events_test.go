//go:build integration

// Integration tests: remote events.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/observer"
	"tutorials/designpatterns/structural/bridge"
)

// TestRemotePressesReachTheDisplay combines Bridge and Observer: two remotes
// publish their device's status after every press on one event bus, and the
// display subscriber never knows which remote or which device sent it.
func TestRemotePressesReachTheDisplay(t *testing.T) {
	bus := observer.NewEventBus()
	var display []string
	bus.Subscribe(observer.NewSubscriber("display", func(_, status string) {
		display = append(display, status)
	}), "device.status")

	tvRemote := bridge.NewBasicRemote(bridge.NewTv())
	radioRemote := bridge.NewAdvancedRemote(bridge.NewRadio())
	publish := func(d bridge.Device) { bus.Publish("device.status", d.Status()) }

	tvRemote.TogglePower()
	publish(tvRemote.Device())
	radioRemote.TogglePower()
	publish(radioRemote.Device())
	if err := radioRemote.Tune(4); err != nil {
		t.Fatal(err)
	}
	publish(radioRemote.Device())
	tvRemote.ChannelDown()
	publish(tvRemote.Device())
	radioRemote.Mute()
	publish(radioRemote.Device())

	want := []string{"Tv: on, volume 30, channel 1", "Radio: on, volume 20, channel 1",
		"Radio: on, volume 20, channel 4", "Tv: on, volume 30, channel 99", "Radio: on, volume 0, channel 4"}
	if !reflect.DeepEqual(display, want) {
		t.Fatalf("display\n got %q\nwant %q", display, want)
	}
}

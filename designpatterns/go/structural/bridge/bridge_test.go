// Unit tests for bridge.go in the bridge package.
//
// Author: Animesh Kumar Dubey

package bridge_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/structural/bridge"
)

func TestDeviceDefaults(t *testing.T) {
	tv, radio := bridge.NewTv(), bridge.NewRadio()
	if tv.Status() != "Tv: off, volume 30, channel 1" || tv.ChannelCount() != 99 {
		t.Fatalf("tv: %q %d", tv.Status(), tv.ChannelCount())
	}
	if radio.Status() != "Radio: off, volume 20, channel 1" || radio.ChannelCount() != 5 {
		t.Fatalf("radio: %q %d", radio.Status(), radio.ChannelCount())
	}
}

func TestDeviceClampsVolume(t *testing.T) {
	tv := bridge.NewTv()
	tv.SetVolume(150)
	if tv.Volume() != 100 {
		t.Fatalf("volume = %d", tv.Volume())
	}
	tv.SetVolume(-5)
	if tv.Volume() != 0 {
		t.Fatalf("volume = %d", tv.Volume())
	}
}

func TestDeviceRejectsUnknownChannel(t *testing.T) {
	radio := bridge.NewRadio()
	for _, c := range []int{0, -1, 6} {
		if err := radio.SetChannel(c); !errors.Is(err, bridge.ErrNoSuchChannel) {
			t.Errorf("SetChannel(%d): %v", c, err)
		}
	}
	if radio.Channel() != 1 {
		t.Fatalf("failed SetChannel changed the channel to %d", radio.Channel())
	}
}

func TestSameRemoteDrivesAnyDevice(t *testing.T) {
	for _, d := range []bridge.Device{bridge.NewTv(), bridge.NewRadio()} {
		r := bridge.NewBasicRemote(d)
		r.TogglePower()
		r.VolumeUp()
		r.ChannelUp()
		if !d.IsEnabled() || d.Channel() != 2 {
			t.Fatalf("%s: %s", d.Name(), d.Status())
		}
	}
}

func TestButtonsIgnoredWhileOff(t *testing.T) {
	tv := bridge.NewTv()
	r := bridge.NewAdvancedRemote(tv)
	r.VolumeUp()
	r.ChannelDown()
	r.Mute()
	if err := r.Tune(500); err != nil {
		t.Fatalf("tune while off must not validate: %v", err)
	}
	if tv.Status() != "Tv: off, volume 30, channel 1" {
		t.Fatalf("status = %q", tv.Status())
	}
}

func TestPowerCycleKeepsSettings(t *testing.T) {
	radio := bridge.NewRadio()
	r := bridge.NewAdvancedRemote(radio)
	r.TogglePower()
	_ = r.Tune(3)
	r.VolumeUp()
	r.TogglePower()
	r.TogglePower()
	if radio.Status() != "Radio: on, volume 30, channel 3" {
		t.Fatalf("status = %q", radio.Status())
	}
}

func TestChannelWrapsBothWays(t *testing.T) {
	radio := bridge.NewRadio()
	r := bridge.NewBasicRemote(radio)
	r.TogglePower()
	r.ChannelDown()
	if radio.Channel() != 5 {
		t.Fatalf("down from 1 = %d", radio.Channel())
	}
	r.ChannelUp()
	if radio.Channel() != 1 {
		t.Fatalf("up from 5 = %d", radio.Channel())
	}
}

func TestRemoteVolumeIsClampedByDevice(t *testing.T) {
	tv := bridge.NewTv()
	r := bridge.NewBasicRemote(tv)
	r.TogglePower()
	for range 10 {
		r.VolumeUp()
	}
	if tv.Volume() != 100 {
		t.Fatalf("volume = %d", tv.Volume())
	}
	for range 20 {
		r.VolumeDown()
	}
	if tv.Volume() != 0 {
		t.Fatalf("volume = %d", tv.Volume())
	}
}

func TestAdvancedMuteAndTune(t *testing.T) {
	tv := bridge.NewTv()
	r := bridge.NewAdvancedRemote(tv)
	r.TogglePower()
	r.Mute()
	if err := r.Tune(42); err != nil {
		t.Fatal(err)
	}
	if err := r.Tune(100); !errors.Is(err, bridge.ErrNoSuchChannel) {
		t.Fatalf("tune 100: %v", err)
	}
	if tv.Status() != "Tv: on, volume 0, channel 42" {
		t.Fatalf("status = %q", tv.Status())
	}
	if r.Device() != bridge.Device(tv) {
		t.Fatal("Device() must return the bridged device")
	}
}

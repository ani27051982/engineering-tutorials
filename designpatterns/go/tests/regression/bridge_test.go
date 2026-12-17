//go:build regression

// Regression tests: bridge.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/designpatterns/structural/bridge"
)

func TestFixtureBridge(t *testing.T) {
	var fx struct {
		Devices map[string]struct {
			Name     string `json:"name"`
			Volume   int    `json:"volume"`
			Channels int    `json:"channels"`
		} `json:"devices"`
		VolumeStep int              `json:"volume_step"`
		Cases      []gof1ScriptCase `json:"cases"`
	}
	loadFixture(t, "bridge", &fx)
	if fx.VolumeStep != bridge.VolumeStep {
		t.Fatalf("VolumeStep = %d, fixture %d", bridge.VolumeStep, fx.VolumeStep)
	}
	for key, want := range fx.Devices {
		d := newDevice(key)
		if d.Name() != want.Name || d.Volume() != want.Volume || d.ChannelCount() != want.Channels {
			t.Errorf("device %s = %s/%d/%d, fixture %+v", key, d.Name(), d.Volume(), d.ChannelCount(), want)
		}
	}

	for _, c := range fx.Cases {
		d := newDevice(c.Device)
		basic := bridge.NewBasicRemote(d)
		var advanced *bridge.AdvancedRemote
		if c.Remote == "advanced" {
			advanced = bridge.NewAdvancedRemote(d)
			basic = advanced.BasicRemote
		}
		for i, op := range c.Ops {
			var err error
			switch gof1Str(op, 0) {
			case "power":
				basic.TogglePower()
			case "volume_up":
				basic.VolumeUp()
			case "volume_down":
				basic.VolumeDown()
			case "channel_up":
				basic.ChannelUp()
			case "channel_down":
				basic.ChannelDown()
			case "mute", "tune":
				// A basic remote has no such button: the method does not
				// exist, so the runner reports the error.
				if advanced == nil {
					checkResult(t, c, i, errorMarker)
					continue
				}
				if gof1Str(op, 0) == "mute" {
					advanced.Mute()
				} else {
					err = advanced.Tune(gof1Num(op, 1))
				}
			default:
				t.Fatalf("unknown op %v", op)
			}
			if err != nil {
				checkResult(t, c, i, errorMarker)
			} else {
				checkResult(t, c, i, basic.Device().Status())
			}
		}
	}
}

func newDevice(kind string) bridge.Device {
	if kind == "tv" {
		return bridge.NewTv()
	}
	return bridge.NewRadio()
}

// Bug: ChannelDown computed (channel-2)%count+1, which is right in Python but
// gives channel 0 in Go, whose % keeps the sign of a negative operand.
func TestRegressionBridgeChannelDownFromOneWrapsToLastNotZero(t *testing.T) {
	for _, d := range []bridge.Device{bridge.NewTv(), bridge.NewRadio()} {
		r := bridge.NewBasicRemote(d)
		r.TogglePower()
		r.ChannelDown()
		if d.Channel() != d.ChannelCount() {
			t.Errorf("%s: channel down from 1 = %d", d.Name(), d.Channel())
		}
	}
}

// Bug: a remote that added VolumeStep itself, without the device clamping,
// pushed the volume to 110.
func TestRegressionBridgeVolumeNeverLeavesZeroToHundred(t *testing.T) {
	radio := bridge.NewRadio()
	r := bridge.NewAdvancedRemote(radio)
	r.TogglePower()
	for range 15 {
		r.VolumeUp()
		if v := radio.Volume(); v < 0 || v > 100 {
			t.Fatalf("volume = %d", v)
		}
	}
	if radio.Volume() != 100 {
		t.Fatalf("volume = %d", radio.Volume())
	}
}

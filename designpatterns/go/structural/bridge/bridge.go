// Package bridge shows the Bridge pattern with remote controls (the
// abstraction) over devices (the implementation). BasicRemote and
// AdvancedRemote talk to any Device through the Device interface only, so the
// same remote drives a Tv or a Radio, and adding a remote or a device is one
// new type instead of one per combination.
//
// Behaviour matches fixtures/regression/bridge.json.
//
// Author: Animesh Kumar Dubey
package bridge

import (
	"errors"
	"fmt"
)

// VolumeStep is how much VolumeUp and VolumeDown change the volume.
const VolumeStep = 10

// ErrNoSuchChannel is returned by SetChannel for a channel outside
// 1..ChannelCount().
var ErrNoSuchChannel = errors.New("bridge: no such channel")

// Device is the implementation side of the bridge: primitive operations that
// every device supports. Remotes are written against this interface only.
type Device interface {
	// Name returns the device's display name, e.g. "Tv".
	Name() string
	// IsEnabled reports whether the device is switched on.
	IsEnabled() bool
	// Enable switches the device on.
	Enable()
	// Disable switches the device off; volume and channel are kept.
	Disable()
	// Volume returns the current volume, 0..100.
	Volume() int
	// SetVolume sets the volume, clamped to 0..100.
	SetVolume(v int)
	// Channel returns the current channel, 1..ChannelCount().
	Channel() int
	// SetChannel tunes to c, or returns ErrNoSuchChannel and changes nothing.
	SetChannel(c int) error
	// ChannelCount returns how many channels the device has.
	ChannelCount() int
	// Status returns e.g. "Tv: on, volume 30, channel 1".
	Status() string
}

// device is the shared state of the concrete devices. The concrete types
// below differ only in their name and starting values.
type device struct {
	name     string
	on       bool
	volume   int
	channel  int
	channels int
}

func (d *device) Name() string      { return d.name }
func (d *device) IsEnabled() bool   { return d.on }
func (d *device) Enable()           { d.on = true }
func (d *device) Disable()          { d.on = false }
func (d *device) Volume() int       { return d.volume }
func (d *device) Channel() int      { return d.channel }
func (d *device) ChannelCount() int { return d.channels }

// SetVolume clamps here, in the device, because the device owns its physical
// range: a remote that forgot to check could otherwise push it to 105.
func (d *device) SetVolume(v int) { d.volume = max(0, min(100, v)) }

func (d *device) SetChannel(c int) error {
	if c < 1 || c > d.channels {
		return fmt.Errorf("%w: %s has no channel %d (1..%d)", ErrNoSuchChannel, d.name, c, d.channels)
	}
	d.channel = c
	return nil
}

func (d *device) Status() string {
	power := "off"
	if d.on {
		power = "on"
	}
	return fmt.Sprintf("%s: %s, volume %d, channel %d", d.name, power, d.volume, d.channel)
}

// Tv is a device with 99 channels; it starts off, at volume 30, channel 1.
type Tv struct{ device }

// NewTv returns a switched-off Tv.
func NewTv() *Tv { return &Tv{device{name: "Tv", volume: 30, channel: 1, channels: 99}} }

// Radio is a device with 5 preset channels; it starts off, at volume 20,
// channel 1.
type Radio struct{ device }

// NewRadio returns a switched-off Radio.
func NewRadio() *Radio { return &Radio{device{name: "Radio", volume: 20, channel: 1, channels: 5}} }

// BasicRemote is the abstraction. Its only link to the device is the Device
// interface (the "bridge"), so it works with every device.
type BasicRemote struct {
	device Device
}

// NewBasicRemote returns a remote for d.
func NewBasicRemote(d Device) *BasicRemote { return &BasicRemote{device: d} }

// Device returns the device this remote controls.
func (r *BasicRemote) Device() Device { return r.device }

// TogglePower switches the device on or off. It is the only button that
// works while the device is off.
func (r *BasicRemote) TogglePower() {
	if r.device.IsEnabled() {
		r.device.Disable()
	} else {
		r.device.Enable()
	}
}

// VolumeUp raises the volume by VolumeStep; the device clamps.
func (r *BasicRemote) VolumeUp() {
	if r.device.IsEnabled() {
		r.device.SetVolume(r.device.Volume() + VolumeStep)
	}
}

// VolumeDown lowers the volume by VolumeStep; the device clamps.
func (r *BasicRemote) VolumeDown() {
	if r.device.IsEnabled() {
		r.device.SetVolume(r.device.Volume() - VolumeStep)
	}
}

// ChannelUp moves to the next channel, wrapping from the last to 1.
func (r *BasicRemote) ChannelUp() {
	if !r.device.IsEnabled() {
		return
	}
	next := r.device.Channel() + 1
	if next > r.device.ChannelCount() {
		next = 1
	}
	// next is always in 1..ChannelCount(), so SetChannel cannot fail.
	_ = r.device.SetChannel(next)
}

// ChannelDown moves to the previous channel, wrapping from 1 to the last.
// The wrap is written out because Go's % keeps the sign of a negative
// operand: (1-2)%n+1 would give channel 0.
func (r *BasicRemote) ChannelDown() {
	if !r.device.IsEnabled() {
		return
	}
	prev := r.device.Channel() - 1
	if prev < 1 {
		prev = r.device.ChannelCount()
	}
	_ = r.device.SetChannel(prev)
}

// AdvancedRemote is a refined abstraction: every BasicRemote button plus
// Mute and Tune, still for any Device.
type AdvancedRemote struct {
	*BasicRemote
}

// NewAdvancedRemote returns an advanced remote for d.
func NewAdvancedRemote(d Device) *AdvancedRemote {
	return &AdvancedRemote{BasicRemote: NewBasicRemote(d)}
}

// Mute sets the volume to 0 (ignored while the device is off).
func (r *AdvancedRemote) Mute() {
	if r.device.IsEnabled() {
		r.device.SetVolume(0)
	}
}

// Tune jumps to channel c. While the device is off nothing happens and c is
// not validated; otherwise an out-of-range c is ErrNoSuchChannel.
func (r *AdvancedRemote) Tune(c int) error {
	if !r.device.IsEnabled() {
		return nil
	}
	return r.device.SetChannel(c)
}

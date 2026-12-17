//! # Bridge
//!
//! Remote controls (the *abstraction*) over devices (the *implementation*).
//! [`BasicRemote`] and [`AdvancedRemote`] hold a `Box<dyn Device>` (that box
//! is the bridge) and talk to it only through the [`Device`] trait, so the
//! same remote drives a [`Tv`] or a [`Radio`], and a new remote or a new device
//! is one new type instead of one per combination.
//!
//! The buttons every remote shares are provided methods of the [`Remote`]
//! trait; a remote type only says how to reach its device.
//!
//! Behaviour matches `designpatterns/fixtures/regression/bridge.json`.
//!
//! ```
//! use designpatterns::structural::bridge::{AdvancedRemote, Radio, Remote};
//! let mut remote = AdvancedRemote::new(Box::new(Radio::new()));
//! remote.toggle_power();
//! remote.channel_down(); // wraps from 1 to 5
//! remote.mute();
//! assert_eq!(remote.device().status(), "Radio: on, volume 0, channel 5");
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// How much [`Remote::volume_up`] and [`Remote::volume_down`] change the volume.
pub const VOLUME_STEP: i32 = 10;

/// A device refused an operation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DeviceError {
    /// The channel is outside `1..=channel_count()`.
    NoSuchChannel {
        /// The device's name.
        device: String,
        /// The channel that was asked for.
        channel: i32,
    },
}

impl fmt::Display for DeviceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DeviceError::NoSuchChannel { device, channel } => {
                write!(f, "{device} has no channel {channel}")
            }
        }
    }
}

impl std::error::Error for DeviceError {}

/// The implementation side: primitive operations every device supports.
pub trait Device {
    /// Display name, e.g. `"Tv"`.
    fn name(&self) -> &str;
    /// Whether the device is switched on.
    fn is_enabled(&self) -> bool;
    /// Switches the device on.
    fn enable(&mut self);
    /// Switches the device off; volume and channel are kept.
    fn disable(&mut self);
    /// Current volume, `0..=100`.
    fn volume(&self) -> i32;
    /// Sets the volume, clamped to `0..=100`. The device clamps because it
    /// owns its physical range; a remote that forgot would push it to 110.
    fn set_volume(&mut self, volume: i32);
    /// Current channel, `1..=channel_count()`.
    fn channel(&self) -> i32;
    /// Tunes to `channel`.
    ///
    /// # Errors
    /// [`DeviceError::NoSuchChannel`] outside `1..=channel_count()`; nothing changes.
    fn set_channel(&mut self, channel: i32) -> Result<(), DeviceError>;
    /// How many channels the device has.
    fn channel_count(&self) -> i32;
    /// For example `Tv: on, volume 30, channel 1`.
    fn status(&self) -> String {
        let power = if self.is_enabled() { "on" } else { "off" };
        format!(
            "{}: {power}, volume {}, channel {}",
            self.name(),
            self.volume(),
            self.channel()
        )
    }
}

/// State shared by the concrete devices, which differ only in name and
/// starting values.
#[derive(Debug, Clone, PartialEq, Eq)]
struct DeviceState {
    name: &'static str,
    on: bool,
    volume: i32,
    channel: i32,
    channels: i32,
}

impl DeviceState {
    fn new(name: &'static str, volume: i32, channels: i32) -> Self {
        DeviceState {
            name,
            on: false,
            volume,
            channel: 1,
            channels,
        }
    }
}

/// Implements [`Device`] for a newtype around [`DeviceState`].
macro_rules! device {
    ($ty:ident) => {
        impl Device for $ty {
            fn name(&self) -> &str {
                self.0.name
            }
            fn is_enabled(&self) -> bool {
                self.0.on
            }
            fn enable(&mut self) {
                self.0.on = true;
            }
            fn disable(&mut self) {
                self.0.on = false;
            }
            fn volume(&self) -> i32 {
                self.0.volume
            }
            fn set_volume(&mut self, volume: i32) {
                self.0.volume = volume.clamp(0, 100);
            }
            fn channel(&self) -> i32 {
                self.0.channel
            }
            fn set_channel(&mut self, channel: i32) -> Result<(), DeviceError> {
                if !(1..=self.0.channels).contains(&channel) {
                    return Err(DeviceError::NoSuchChannel {
                        device: self.0.name.to_string(),
                        channel,
                    });
                }
                self.0.channel = channel;
                Ok(())
            }
            fn channel_count(&self) -> i32 {
                self.0.channels
            }
        }
    };
}

/// A TV: starts off, volume 30, channel 1, 99 channels.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Tv(DeviceState);

impl Tv {
    /// A switched-off TV.
    pub fn new() -> Self {
        Tv(DeviceState::new("Tv", 30, 99))
    }
}

impl Default for Tv {
    fn default() -> Self {
        Self::new()
    }
}

/// A radio: starts off, volume 20, channel 1, 5 preset channels.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Radio(DeviceState);

impl Radio {
    /// A switched-off radio.
    pub fn new() -> Self {
        Radio(DeviceState::new("Radio", 20, 5))
    }
}

impl Default for Radio {
    fn default() -> Self {
        Self::new()
    }
}

device!(Tv);
device!(Radio);

/// The abstraction: buttons built from [`Device`] primitives. While the
/// device is off, every button but power is ignored (nothing changes and
/// nothing is validated); that rule lives here, in the remote.
pub trait Remote {
    /// The device this remote controls.
    fn device(&self) -> &dyn Device;
    /// Mutable access to the device.
    fn device_mut(&mut self) -> &mut dyn Device;

    /// Switches the device on or off.
    fn toggle_power(&mut self) {
        let d = self.device_mut();
        if d.is_enabled() {
            d.disable();
        } else {
            d.enable();
        }
    }

    /// Raises the volume by [`VOLUME_STEP`]; the device clamps.
    fn volume_up(&mut self) {
        let d = self.device_mut();
        if d.is_enabled() {
            d.set_volume(d.volume() + VOLUME_STEP);
        }
    }

    /// Lowers the volume by [`VOLUME_STEP`]; the device clamps.
    fn volume_down(&mut self) {
        let d = self.device_mut();
        if d.is_enabled() {
            d.set_volume(d.volume() - VOLUME_STEP);
        }
    }

    /// Next channel, wrapping from the last to 1.
    fn channel_up(&mut self) {
        let d = self.device_mut();
        if d.is_enabled() {
            let next = if d.channel() >= d.channel_count() {
                1
            } else {
                d.channel() + 1
            };
            // `next` is always in range, so this cannot fail.
            let _ = d.set_channel(next);
        }
    }

    /// Previous channel, wrapping from 1 to the last. Written out because
    /// `%` keeps the sign in Rust: `(1 - 2) % n + 1` would be channel 0.
    fn channel_down(&mut self) {
        let d = self.device_mut();
        if d.is_enabled() {
            let prev = if d.channel() <= 1 {
                d.channel_count()
            } else {
                d.channel() - 1
            };
            let _ = d.set_channel(prev);
        }
    }
}

/// The plain remote: power, volume and channel buttons.
pub struct BasicRemote {
    device: Box<dyn Device>,
}

impl BasicRemote {
    /// A remote for any device.
    pub fn new(device: Box<dyn Device>) -> Self {
        BasicRemote { device }
    }
}

impl Remote for BasicRemote {
    fn device(&self) -> &dyn Device {
        self.device.as_ref()
    }
    fn device_mut(&mut self) -> &mut dyn Device {
        self.device.as_mut()
    }
}

impl fmt::Debug for BasicRemote {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "BasicRemote({})", self.device.status())
    }
}

/// A refined abstraction: every [`Remote`] button plus [`mute`](Self::mute)
/// and [`tune`](Self::tune), still for any device.
pub struct AdvancedRemote {
    device: Box<dyn Device>,
}

impl AdvancedRemote {
    /// A remote for any device.
    pub fn new(device: Box<dyn Device>) -> Self {
        AdvancedRemote { device }
    }

    /// Sets the volume to 0 (ignored while the device is off).
    pub fn mute(&mut self) {
        if self.device.is_enabled() {
            self.device.set_volume(0);
        }
    }

    /// Jumps to `channel` (ignored, and not validated, while the device is off).
    ///
    /// # Errors
    /// [`DeviceError::NoSuchChannel`] when the device is on and has no such channel.
    pub fn tune(&mut self, channel: i32) -> Result<(), DeviceError> {
        if !self.device.is_enabled() {
            return Ok(());
        }
        self.device.set_channel(channel)
    }
}

impl Remote for AdvancedRemote {
    fn device(&self) -> &dyn Device {
        self.device.as_ref()
    }
    fn device_mut(&mut self) -> &mut dyn Device {
        self.device.as_mut()
    }
}

impl fmt::Debug for AdvancedRemote {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "AdvancedRemote({})", self.device.status())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_defaults() {
        assert_eq!(Tv::new().status(), "Tv: off, volume 30, channel 1");
        assert_eq!(Tv::new().channel_count(), 99);
        assert_eq!(Radio::new().status(), "Radio: off, volume 20, channel 1");
        assert_eq!(Radio::new().channel_count(), 5);
    }

    #[test]
    fn device_clamps_volume() {
        let mut tv = Tv::new();
        tv.set_volume(150);
        assert_eq!(tv.volume(), 100);
        tv.set_volume(-5);
        assert_eq!(tv.volume(), 0);
    }

    #[test]
    fn device_rejects_unknown_channels_and_changes_nothing() {
        let mut radio = Radio::new();
        for c in [0, -1, 6] {
            assert_eq!(
                radio.set_channel(c),
                Err(DeviceError::NoSuchChannel {
                    device: "Radio".into(),
                    channel: c
                })
            );
        }
        assert_eq!(radio.channel(), 1);
    }

    #[test]
    fn same_remote_type_drives_any_device() {
        let devices: Vec<Box<dyn Device>> = vec![Box::new(Tv::new()), Box::new(Radio::new())];
        for d in devices {
            let mut r = BasicRemote::new(d);
            r.toggle_power();
            r.volume_up();
            r.channel_up();
            assert!(r.device().is_enabled());
            assert_eq!(r.device().channel(), 2);
        }
    }

    #[test]
    fn buttons_are_ignored_while_off() {
        let mut r = AdvancedRemote::new(Box::new(Tv::new()));
        r.volume_up();
        r.channel_down();
        r.mute();
        assert_eq!(r.tune(500), Ok(()));
        assert_eq!(r.device().status(), "Tv: off, volume 30, channel 1");
    }

    #[test]
    fn power_cycle_keeps_settings() {
        let mut r = AdvancedRemote::new(Box::new(Radio::new()));
        r.toggle_power();
        r.tune(3).unwrap();
        r.volume_up();
        r.toggle_power();
        r.toggle_power();
        assert_eq!(r.device().status(), "Radio: on, volume 30, channel 3");
    }

    #[test]
    fn channels_wrap_both_ways() {
        let mut r = BasicRemote::new(Box::new(Radio::new()));
        r.toggle_power();
        r.channel_down();
        assert_eq!(r.device().channel(), 5);
        r.channel_up();
        assert_eq!(r.device().channel(), 1);
    }

    #[test]
    fn remote_volume_is_clamped_by_the_device() {
        let mut r = BasicRemote::new(Box::new(Tv::new()));
        r.toggle_power();
        (0..10).for_each(|_| r.volume_up());
        assert_eq!(r.device().volume(), 100);
        (0..20).for_each(|_| r.volume_down());
        assert_eq!(r.device().volume(), 0);
    }

    #[test]
    fn advanced_mute_and_tune() {
        let mut r = AdvancedRemote::new(Box::new(Tv::new()));
        r.toggle_power();
        r.mute();
        r.tune(42).unwrap();
        assert!(r.tune(100).is_err());
        assert_eq!(r.device().status(), "Tv: on, volume 0, channel 42");
    }
}

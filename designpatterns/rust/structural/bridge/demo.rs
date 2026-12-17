//! Runnable demo of the Bridge lesson: remotes (the abstraction) and devices
//! (the implementation) vary independently, joined by a `Box<dyn Device>`.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_bridge
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::bridge::{AdvancedRemote, BasicRemote, Radio, Remote, Tv};

/// Drives a TV with the basic remote and a radio with the advanced one, shows
/// channel wrap-around and the error for tuning to a missing channel.
fn main() {
    println!("== Bridge (Remote x Device) ==");

    let mut basic = BasicRemote::new(Box::new(Tv::new()));
    println!("BasicRemote(Tv) -> {}", basic.device().status());
    basic.toggle_power();
    basic.volume_up();
    basic.channel_up();
    println!(
        "toggle_power, volume_up, channel_up -> {}",
        basic.device().status()
    );

    // Same remote code, different device: neither side knows the other's type.
    let mut advanced = AdvancedRemote::new(Box::new(Radio::new()));
    advanced.toggle_power();
    println!(
        "AdvancedRemote(Radio) toggle_power -> {}",
        advanced.device().status()
    );

    // Edge case: channel_down from channel 1 wraps to the last channel.
    advanced.channel_down();
    println!("channel_down from 1 -> {}", advanced.device().status());
    advanced.mute();
    println!("mute -> {}", advanced.device().status());

    match advanced.tune(3) {
        Ok(()) => println!("tune(3) -> {}", advanced.device().status()),
        Err(e) => println!("tune(3) -> error: {e}"),
    }
    // Error path: the device rejects a channel outside its range and keeps
    // its old channel.
    match advanced.tune(99) {
        Ok(()) => println!("tune(99) -> unexpected {}", advanced.device().status()),
        Err(e) => println!(
            "tune(99) -> error: {e} (still {})",
            advanced.device().status()
        ),
    }
}

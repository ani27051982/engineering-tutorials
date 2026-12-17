//! Bridge + observer: two remotes publish their device's status after every
//! press on one event bus; the display subscriber never knows which remote or
//! which device produced it.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::behavioral::observer::EventBus;
use designpatterns::structural::bridge::{AdvancedRemote, BasicRemote, Radio, Remote, Tv};

#[test]
fn presses_on_any_remote_reach_the_display() {
    let display = Rc::new(RefCell::new(Vec::<String>::new()));
    let mut bus: EventBus = EventBus::new();
    let sink = Rc::clone(&display);
    bus.subscribe_with("display", "device.status", move |_, status: &String| {
        sink.borrow_mut().push(status.clone())
    });

    let mut tv_remote = BasicRemote::new(Box::new(Tv::new()));
    let mut radio_remote = AdvancedRemote::new(Box::new(Radio::new()));
    // Any remote, any device: the publisher only needs the Remote trait.
    let mut publish = |remote: &dyn Remote| {
        bus.publish("device.status", &remote.device().status());
    };

    tv_remote.toggle_power();
    publish(&tv_remote);
    radio_remote.toggle_power();
    publish(&radio_remote);
    radio_remote.tune(4).unwrap();
    publish(&radio_remote);
    tv_remote.channel_down();
    publish(&tv_remote);
    radio_remote.mute();
    publish(&radio_remote);

    assert_eq!(
        *display.borrow(),
        [
            "Tv: on, volume 30, channel 1",
            "Radio: on, volume 20, channel 1",
            "Radio: on, volume 20, channel 4",
            "Tv: on, volume 30, channel 99",
            "Radio: on, volume 0, channel 4"
        ]
    );
}

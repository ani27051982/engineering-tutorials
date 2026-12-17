//! Named regression tests for the gof1 patterns (Abstract Factory, Bridge,
//! Composite, Flyweight). The test name is the bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use std::rc::Rc;

use designpatterns::creational::abstractfactory::{factory_for, themes, LoginDialog, WidgetError};
use designpatterns::structural::bridge::{BasicRemote, Device, Radio, Remote, Tv};
use designpatterns::structural::composite::{Directory, File, FsError, Node};
use designpatterns::structural::flyweight::{Forest, TreeFactory, TreeTypeError};

/// Bug: `factory_for` fell back to the light factory for an unknown name, so
/// a configuration typo ("drak") silently gave the wrong theme.
#[test]
fn abstractfactory_unknown_theme_does_not_fall_back_to_a_default() {
    assert_eq!(
        factory_for("drak").err(),
        Some(WidgetError::UnknownTheme("drak".into()))
    );
}

/// Bug: the dialog built one widget with a concrete light type, so a dark
/// dialog showed a light Cancel button.
#[test]
fn abstractfactory_dialog_never_mixes_themes() {
    for theme in themes() {
        let dialog = LoginDialog::new(factory_for(theme).unwrap()).unwrap();
        let prefix = if theme == "dark" { "[Dark " } else { "[Light " };
        assert!(
            dialog.render().iter().all(|line| line.starts_with(prefix)),
            "{theme}: {:?}",
            dialog.render()
        );
    }
}

/// Bug: `channel_down` computed `(channel - 2) % count + 1`, right in Python
/// but channel 0 in Rust, whose `%` keeps the sign.
#[test]
fn bridge_channel_down_from_one_wraps_to_the_last_channel_not_zero() {
    let devices: Vec<Box<dyn Device>> = vec![Box::new(Tv::new()), Box::new(Radio::new())];
    for device in devices {
        let mut remote = BasicRemote::new(device);
        remote.toggle_power();
        remote.channel_down();
        let d = remote.device();
        assert_eq!(d.channel(), d.channel_count(), "{}", d.name());
    }
}

/// Bug: a remote that added the step itself, without the device clamping,
/// pushed the volume past 100.
#[test]
fn bridge_volume_never_leaves_zero_to_hundred() {
    let mut remote = BasicRemote::new(Box::new(Radio::new()));
    remote.toggle_power();
    for _ in 0..15 {
        remote.volume_up();
        assert!((0..=100).contains(&remote.device().volume()));
    }
    assert_eq!(remote.device().volume(), 100);
}

/// Bug: `add` checked only "child is self", so adding an ancestor closed a
/// cycle (and leaked the `Rc`s) and `size()` overflowed the stack.
#[test]
fn composite_adding_an_ancestor_is_a_cycle() {
    let a = Directory::new("a").unwrap();
    let b = Directory::new("b").unwrap();
    let c = Directory::new("c").unwrap();
    a.add(b.clone()).unwrap();
    b.add(c.clone()).unwrap();
    assert_eq!(c.add(a.clone()), Err(FsError::Cycle("a".into())));
    assert_eq!((a.size(), c.file_count()), (0, 0));
    assert_eq!(
        Rc::strong_count(&a),
        1,
        "a failed add must not keep a reference"
    );
}

/// Bug: matching with `name.contains(".txt")` found `notes.txt.bak` and the
/// extension-less dotfile `.txt`.
#[test]
fn composite_extension_is_the_text_after_the_last_dot() {
    let d = Directory::new("d").unwrap();
    for name in ["notes.txt.bak", ".txt", "a.txt"] {
        d.add(File::new(name, 1).unwrap()).unwrap();
    }
    assert_eq!(d.find_by_extension("txt"), ["d/a.txt"]);
}

/// Bug: listing children in insertion order (or case-insensitively) made the
/// output differ between runs and languages.
#[test]
fn composite_listing_uses_ordinal_name_order() {
    let p = Directory::new("p").unwrap();
    for name in ["src", "app.bin", "README", "Build"] {
        p.add(File::new(name, 0).unwrap()).unwrap();
    }
    assert_eq!(
        p.listing(),
        [
            "p/ (0 B)",
            "  Build (0 B)",
            "  README (0 B)",
            "  app.bin (0 B)",
            "  src (0 B)"
        ]
    );
}

/// Bug: a cache key of `name + color + texture` merged ("ab","c","d") and
/// ("a","bc","d") into one type.
#[test]
fn flyweight_cache_key_keeps_fields_apart() {
    let f = TreeFactory::new();
    let a = f.get_tree_type("ab", "c", "d").unwrap();
    let b = f.get_tree_type("a", "bc", "d").unwrap();
    assert!(!Rc::ptr_eq(&a, &b));
    assert_eq!(f.type_count(), 2);
}

/// Bug: creating and caching the type before validating left a type with a
/// blank field behind after the plant was rejected.
#[test]
fn flyweight_rejected_plant_leaves_no_type_behind() {
    let mut forest = Forest::new();
    assert_eq!(
        forest.plant_tree(0, 0, "Oak", "green", " "),
        Err(TreeTypeError::BlankField("texture"))
    );
    assert_eq!(forest.type_count(), 0);
    assert_eq!(forest.memory_estimate().with_flyweight, 0);
}

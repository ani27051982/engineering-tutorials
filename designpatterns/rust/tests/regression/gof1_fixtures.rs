//! Replays the four gof1 fixtures (`abstractfactory.json`, `bridge.json`,
//! `composite.json`, `flyweight.json`). Each case is an operation script:
//! `expected[i]` is the result of `ops[i]`, `null` for "returns nothing" and
//! `"error"` for "must fail".
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::rc::Rc;

use serde_json::{json, Value};

use designpatterns::creational::abstractfactory::{factory_for, themes, LoginDialog};
use designpatterns::structural::bridge::{
    AdvancedRemote, BasicRemote, Device, Radio, Remote, Tv, VOLUME_STEP,
};
use designpatterns::structural::composite::{Directory, File, Node};
use designpatterns::structural::flyweight::{Forest, COORDINATE_BYTES, REFERENCE_BYTES};

use crate::fixtures::{self, name, str_of};

const ERROR: &str = "error";

/// Runs every op of every case through `apply` and compares with `expected`.
fn replay<S>(
    fixture: &str,
    mut fresh: impl FnMut(&Value) -> S,
    apply: impl Fn(&mut S, &[Value]) -> Value,
) {
    let data = fixtures::load(fixture);
    for case in fixtures::cases(&data) {
        let mut state = fresh(case);
        let ops = case["ops"].as_array().expect("ops");
        let expected = case["expected"].as_array().expect("expected");
        assert_eq!(ops.len(), expected.len(), "{}", name(case));
        for (i, (op, want)) in ops.iter().zip(expected).enumerate() {
            let got = apply(&mut state, op.as_array().expect("op is a list"));
            assert_eq!(&got, want, "{}: op {i} {op}", name(case));
        }
    }
}

fn arg_str(op: &[Value], i: usize) -> &str {
    op[i].as_str().expect("string argument")
}

fn arg_i64(op: &[Value], i: usize) -> i64 {
    op[i].as_i64().expect("integer argument")
}

/// `Ok(())` → `null`, `Err(_)` → `"error"`.
fn unit<E>(result: Result<(), E>) -> Value {
    match result {
        Ok(()) => Value::Null,
        Err(_) => json!(ERROR),
    }
}

#[test]
fn abstractfactory_fixture() {
    let data = fixtures::load("abstractfactory");
    assert_eq!(data["themes"], json!(themes()));
    replay(
        "abstractfactory",
        |_| (),
        |_, op| {
            let Ok(factory) = factory_for(arg_str(op, 1)) else {
                return json!(ERROR);
            };
            let rendered = match arg_str(op, 0) {
                "factory" => Ok(json!(factory.theme())),
                "button" => factory
                    .create_button(arg_str(op, 2))
                    .map(|b| json!(b.render())),
                "checkbox" => factory
                    .create_checkbox(arg_str(op, 2), op[3].as_bool().expect("bool"))
                    .map(|c| json!(c.render())),
                "dialog" => LoginDialog::new(factory).map(|d| json!(d.render())),
                other => panic!("unknown op {other}"),
            };
            rendered.unwrap_or_else(|_| json!(ERROR))
        },
    );
}

/// The remote under test. The basic remote has no `mute` or `tune` method,
/// so the runner itself reports those ops as errors (the contract's rule for
/// statically typed languages).
enum AnyRemote {
    Basic(BasicRemote),
    Advanced(AdvancedRemote),
}

impl AnyRemote {
    fn remote(&mut self) -> &mut dyn Remote {
        match self {
            AnyRemote::Basic(r) => r,
            AnyRemote::Advanced(r) => r,
        }
    }
}

/// Presses one button. `Err` means the op must fail: the device refused it,
/// or the remote has no such button.
fn press(state: &mut AnyRemote, op: &[Value]) -> Result<(), ()> {
    match (arg_str(op, 0), state) {
        ("power", s) => s.remote().toggle_power(),
        ("volume_up", s) => s.remote().volume_up(),
        ("volume_down", s) => s.remote().volume_down(),
        ("channel_up", s) => s.remote().channel_up(),
        ("channel_down", s) => s.remote().channel_down(),
        ("mute", AnyRemote::Advanced(r)) => r.mute(),
        ("tune", AnyRemote::Advanced(r)) => {
            let channel = i32::try_from(arg_i64(op, 1)).expect("channel fits i32");
            return r.tune(channel).map_err(|_| ());
        }
        ("mute" | "tune", AnyRemote::Basic(_)) => return Err(()),
        (other, _) => panic!("unknown op {other}"),
    }
    Ok(())
}

fn new_device(kind: &str) -> Box<dyn Device> {
    match kind {
        "tv" => Box::new(Tv::new()),
        "radio" => Box::new(Radio::new()),
        other => panic!("unknown device {other}"),
    }
}

#[test]
fn bridge_fixture() {
    let data = fixtures::load("bridge");
    assert_eq!(data["volume_step"], json!(VOLUME_STEP));
    for (key, spec) in data["devices"].as_object().expect("devices") {
        let d = new_device(key);
        assert_eq!(
            json!({"name": d.name(), "volume": d.volume(), "channels": d.channel_count()}),
            *spec
        );
    }
    replay(
        "bridge",
        |case| {
            let device = new_device(str_of(case, "device"));
            match str_of(case, "remote") {
                "basic" => AnyRemote::Basic(BasicRemote::new(device)),
                _ => AnyRemote::Advanced(AdvancedRemote::new(device)),
            }
        },
        |state, op| {
            if press(state, op).is_ok() {
                json!(state.remote().device().status())
            } else {
                json!(ERROR)
            }
        },
    );
}

#[test]
fn composite_fixture() {
    replay(
        "composite",
        |_| HashMap::<String, Rc<dyn Node>>::new(),
        |nodes, op| {
            let key = arg_str(op, 1).to_string();
            match arg_str(op, 0) {
                "dir" => match Directory::new(&key) {
                    Ok(d) => {
                        nodes.insert(key, d);
                        Value::Null
                    }
                    Err(_) => json!(ERROR),
                },
                // A negative size cannot become a u64: the failed conversion is
                // the error, as the contract specifies for Rust.
                "file" => match u64::try_from(arg_i64(op, 2))
                    .ok()
                    .map(|size| File::new(&key, size))
                {
                    Some(Ok(f)) => {
                        nodes.insert(key, f);
                        Value::Null
                    }
                    _ => json!(ERROR),
                },
                "add" => {
                    let child = Rc::clone(&nodes[arg_str(op, 2)]);
                    unit(nodes[&key].add(child))
                }
                "size" => json!(nodes[&key].size()),
                "file_count" => json!(nodes[&key].file_count()),
                "find" => json!(nodes[&key].find_by_extension(arg_str(op, 2))),
                "listing" => json!(nodes[&key].listing()),
                other => panic!("unknown op {other}"),
            }
        },
    );
}

#[test]
fn flyweight_fixture() {
    let data = fixtures::load("flyweight");
    assert_eq!(data["coordinate_bytes"], json!(COORDINATE_BYTES));
    assert_eq!(data["reference_bytes"], json!(REFERENCE_BYTES));
    replay(
        "flyweight",
        |_| Forest::new(),
        |forest, op| match arg_str(op, 0) {
            "plant" => {
                let planted = forest.plant_tree(
                    arg_i64(op, 1),
                    arg_i64(op, 2),
                    arg_str(op, 3),
                    arg_str(op, 4),
                    arg_str(op, 5),
                );
                unit(planted.map(|_| ()))
            }
            "tree_count" => json!(forest.tree_count()),
            "type_count" => json!(forest.type_count()),
            "draw" => json!(forest.draw()),
            "memory" => {
                let m = forest.memory_estimate();
                json!([m.with_flyweight, m.without_flyweight, m.saved])
            }
            other => panic!("unknown op {other}"),
        },
    );
}

//! Runnable demo of the Mediator lesson: users never talk to each other
//! directly; the `ChatRoom` routes every message.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_mediator
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::mediator::{ChatRoom, User};

/// Joins three users, broadcasts and sends a direct message, removes a
/// member, and shows the errors the room enforces.
fn main() {
    println!("== Mediator (ChatRoom) ==");

    let room = ChatRoom::new();
    let alice = User::new("alice", &room);
    let bob = User::new("bob", &room);
    let carol = User::new("carol", &room);
    for user in [&alice, &bob, &carol] {
        if let Err(e) = room.join(user) {
            println!("join({}) -> error: {e}", user.name());
        }
    }
    println!("members() -> {:?}", room.members());

    // Broadcast goes to everyone except the sender; the count is returned.
    println!(
        "alice.send(\"hi all\") -> delivered to {:?}",
        alice.send("hi all")
    );
    println!(
        "bob.send_to(\"alice\", \"psst\") -> {:?}",
        bob.send_to("alice", "psst")
    );
    println!("alice.received() -> {:?}", alice.received());
    println!("carol.received() -> {:?}", carol.received());

    println!("room.leave(carol) -> {:?}", room.leave(&carol));
    println!(
        "bob.send(\"carol left?\") -> delivered to {:?}",
        bob.send("carol left?")
    );

    // The room holds Weak references: dropping a user removes them from the
    // room without any explicit leave, and no Rc cycle keeps them alive.
    drop(bob);
    println!("drop(bob); members() -> {:?}", room.members());

    // Error paths.
    let show = |label: &str, r: Result<(), designpatterns::behavioral::mediator::ChatError>| match r
    {
        Ok(()) => println!("{label} -> ok"),
        Err(e) => println!("{label} -> error: {e}"),
    };
    show("room.join(alice) again", room.join(&alice));
    show("alice.send_to(\"alice\", ..)", alice.send_to("alice", "me"));
    show("alice.send_to(\"zoe\", ..)", alice.send_to("zoe", "hello"));
    match carol.send("anyone?") {
        Ok(n) => println!("carol (left) send -> unexpected {n}"),
        Err(e) => println!("carol.send after leaving -> error: {e}"),
    }
}

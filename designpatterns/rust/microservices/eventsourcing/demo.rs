//! Runnable demo of the Event Sourcing lesson: an account's state is never
//! stored; it is rebuilt by replaying its events from an append-only store.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_eventsourcing
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::eventsourcing::{
    AccountEvent, AccountService, BankAccount, EventStore,
};

/// Opens an account, deposits and withdraws, replays the stream, shows an
/// optimistic-concurrency conflict, business-rule errors, and closing.
fn main() {
    println!("== Event Sourcing (bank account) ==");

    let mut accounts = AccountService::new(EventStore::new());
    println!(
        "open_account(a1, ann) -> version {:?}",
        accounts.open_account("a1", "ann")
    );
    println!(
        "deposit(a1, 5000) -> version {:?}",
        accounts.deposit("a1", 5_000)
    );
    println!(
        "withdraw(a1, 1200) -> version {:?}",
        accounts.withdraw("a1", 1_200)
    );
    println!("balance(a1) -> {:?}", accounts.balance("a1"));
    println!("history(a1) -> {:?}", accounts.history("a1"));

    // State is a fold over the events: replaying gives the same account.
    let replayed = BankAccount::replay("a1", accounts.store().read_stream("a1"));
    println!(
        "BankAccount::replay(a1) -> owner {}, balance {}, open {}, version {}",
        replayed.owner, replayed.balance_cents, replayed.is_open, replayed.version
    );
    // Edge case: replaying only the first two events shows an earlier state.
    let earlier = BankAccount::replay("a1", &accounts.store().read_stream("a1")[..2]);
    println!(
        "replay of the first 2 events -> balance {}",
        earlier.balance_cents
    );

    // Optimistic concurrency: a writer that read version 1 can't append now.
    let stale = accounts.store_mut().append(
        "a1",
        1,
        vec![AccountEvent::MoneyDeposited { amount_cents: 100 }],
    );
    println!(
        "append(a1, expected 1) -> {:?}",
        stale.map_err(|e| e.to_string())
    );

    // Error paths: business rules reject the command, and no event is stored.
    for (label, r) in [
        ("withdraw(a1, 9999)", accounts.withdraw("a1", 9_999)),
        ("deposit(a1, -5)", accounts.deposit("a1", -5)),
        (
            "close_account(a1) with money in it",
            accounts.close_account("a1"),
        ),
        ("deposit(zz, 100)", accounts.deposit("zz", 100)),
        ("open_account(a1) again", accounts.open_account("a1", "bob")),
    ] {
        match r {
            Ok(v) => println!("{label} -> unexpected version {v}"),
            Err(e) => println!("{label} -> error: {e}"),
        }
    }

    let _ = accounts.withdraw("a1", 3_800);
    println!(
        "withdraw(a1, 3800); close_account(a1) -> {:?}",
        accounts.close_account("a1").map_err(|e| e.to_string())
    );
    println!(
        "deposit after close -> {:?}",
        accounts.deposit("a1", 1).map_err(|e| e.to_string())
    );
    println!(
        "read_all(0) positions -> {:?}",
        accounts
            .store()
            .read_all(0)
            .iter()
            .map(|r| (r.position, r.event.type_name()))
            .collect::<Vec<_>>()
    );
}

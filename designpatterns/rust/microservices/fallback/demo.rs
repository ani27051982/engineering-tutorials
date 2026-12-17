//! Runnable demo of the Fallback lesson: `FallbackChain` tries the primary,
//! then its last good value (cache), then a default, and says which it used.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_fallback
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;

use designpatterns::microservices::fallback::{FallbackChain, FallbackError, FallbackResult};

/// Serves recommendations while the engine is up, then down (cache hit), then
/// down for a user never cached (default), and finally with no default.
fn main() {
    println!("== Fallback (FallbackChain) ==");

    // The engine's health is a Cell so the demo can switch it off between calls.
    let engine_up = Cell::new(true);
    let mut chain = FallbackChain::new(|user: &str| {
        if engine_up.get() {
            Ok(vec![format!("picked for {user}")])
        } else {
            Err("recommendation engine timeout".to_string())
        }
    })
    .with_default(|| Ok::<_, String>(vec!["bestsellers".to_string()]));

    let show = |label: &str, r: Result<FallbackResult<Vec<String>>, FallbackError>| match r {
        Ok(FallbackResult { value, source }) => println!("{label} -> {value:?} from {source}"),
        Err(e) => println!("{label} -> error: {e}"),
    };

    show("get(user-1), engine up", chain.get("user-1"));
    println!("cached(user-1) -> {:?}", chain.cached("user-1"));

    engine_up.set(false);
    // The last good answer is better than nothing...
    show("get(user-1), engine down", chain.get("user-1"));
    // ...and with no cached answer the default keeps the page working.
    show("get(user-2), engine down", chain.get("user-2"));

    // Error path: with no default and no cache, every failure is reported.
    let mut strict = FallbackChain::new(|_: &str| Err::<Vec<String>, _>("engine down"));
    show("no default: get(user-3)", strict.get("user-3"));
}

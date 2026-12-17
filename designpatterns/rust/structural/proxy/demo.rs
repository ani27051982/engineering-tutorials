//! Runnable demo of the Proxy lesson: a caching proxy and an access-control
//! proxy stand in front of a slow `DataService` with the same interface.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_proxy
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::proxy::{
    AccessControlProxy, CachingProxy, DataService, SlowDataService,
};

/// Shows cache hits and misses, cache invalidation after an update, a missing
/// key, and a caller the access-control proxy turns away.
fn main() {
    println!("== Proxy (DataService) ==");

    let mut cache = CachingProxy::new(SlowDataService::new(&[
        ("user:1", "Ann"),
        ("user:2", "Bob"),
    ]));
    for key in ["user:1", "user:1", "user:2"] {
        println!("caching.fetch({key:?}) -> {:?}", cache.fetch(key));
    }
    println!(
        "hits {}, misses {}, real service calls {}",
        cache.hits(),
        cache.misses(),
        cache.inner().call_count()
    );

    // A cache only stays correct if writes invalidate it.
    cache.inner_mut().update("user:1", "Annie");
    println!(
        "update user:1 -> fetch without invalidate -> {:?} (stale)",
        cache.fetch("user:1")
    );
    cache.invalidate("user:1");
    println!(
        "invalidate(\"user:1\"); fetch -> {:?}",
        cache.fetch("user:1")
    );

    // Error path: a missing key is an Err from the real service.
    match cache.fetch("user:9") {
        Ok(v) => println!("fetch(\"user:9\") -> unexpected {v}"),
        Err(e) => println!("fetch(\"user:9\") -> error: {e}"),
    }

    let mut guarded = AccessControlProxy::new(
        SlowDataService::new(&[("salary:ann", "100")]),
        "admin",
        &["admin", "hr"],
    );
    println!(
        "access(admin).fetch(\"salary:ann\") -> {:?}",
        guarded.fetch("salary:ann")
    );
    guarded.set_caller("intern");
    match guarded.fetch("salary:ann") {
        Ok(v) => println!("access(intern).fetch -> unexpected {v}"),
        Err(e) => println!(
            "access(intern).fetch(\"salary:ann\") -> error: {e} (real calls {})",
            guarded.inner().call_count()
        ),
    }
}

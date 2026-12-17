//! Runnable demo of the Feature Flags lesson: a flag is evaluated per user by
//! kill switch, allow/deny lists, attribute rules and a stable percentage rollout.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_featureflags
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::featureflags::{
    AttributeRule, EvaluationContext, FeatureFlags, FlagDefinition,
};

/// Defines a flag, evaluates it for several users (printing the reason),
/// widens the rollout, uses the kill switch, and shows the error paths.
fn main() {
    println!("== Feature Flags ==");

    let mut flags = FeatureFlags::new();
    let defined = flags.define(FlagDefinition {
        allowlist: vec!["qa-1".to_string()],
        denylist: vec!["vip-7".to_string()],
        rules: vec![AttributeRule::new("country", "DE", true)],
        rollout_percent: 10,
        ..FlagDefinition::new("new-checkout")
    });
    println!(
        "define(new-checkout: allow qa-1, deny vip-7, country=DE, rollout 10 %) -> {defined:?}"
    );

    let users = [
        EvaluationContext::new("qa-1"),
        EvaluationContext::new("vip-7").with_attribute("country", "DE"),
        EvaluationContext::new("u-100").with_attribute("country", "DE"),
        EvaluationContext::new("u-101").with_attribute("country", "FR"),
    ];
    // The order of checks decides: the denylist beats the DE rule for vip-7.
    for ctx in &users {
        let e = flags.evaluate("new-checkout", ctx, false);
        println!(
            "evaluate(new-checkout, {}) -> {} ({})",
            ctx.user_id, e.value, e.reason
        );
    }

    // The rollout is a stable hash: widening it only ever adds users.
    for percent in [10, 50, 100] {
        let _ = flags.set_rollout("new-checkout", percent);
        let on = (0..1000)
            .filter(|i| {
                flags.is_enabled(
                    "new-checkout",
                    &EvaluationContext::new(&format!("user-{i}")),
                    false,
                )
            })
            .count();
        println!("set_rollout({percent}) -> {on} of 1000 plain users enabled");
    }

    // The kill switch turns it off for everyone, allowlist included.
    let _ = flags.kill("new-checkout");
    let e = flags.evaluate("new-checkout", &users[0], true);
    println!(
        "kill(new-checkout); evaluate(qa-1) -> {} ({})",
        e.value, e.reason
    );
    let _ = flags.enable("new-checkout");
    println!(
        "enable(new-checkout); is_enabled(qa-1) -> {}",
        flags.is_enabled("new-checkout", &users[0], false)
    );

    // Edge case: an unknown flag falls back to the caller's default.
    let e = flags.evaluate("dark-mode", &users[0], true);
    println!(
        "evaluate(dark-mode, default true) -> {} ({})",
        e.value, e.reason
    );

    // Error paths.
    println!(
        "define(new-checkout) again -> {:?}",
        flags
            .define(FlagDefinition::new("new-checkout"))
            .map_err(|e| e.to_string())
    );
    println!(
        "define(\"\") -> {:?}",
        flags
            .define(FlagDefinition::new(""))
            .map_err(|e| e.to_string())
    );
    println!(
        "set_rollout(new-checkout, 150) -> {:?}",
        flags
            .set_rollout("new-checkout", 150)
            .map_err(|e| e.to_string())
    );
    println!(
        "kill(dark-mode) -> {:?}",
        flags.kill("dark-mode").map_err(|e| e.to_string())
    );
}

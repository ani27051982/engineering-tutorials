//! Runnable demo of the Builder lesson: `HttpRequest::builder()` assembles a
//! request step by step and validates it once in `build()`.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example creational_builder
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::time::Duration;

use designpatterns::creational::builder::{HttpRequest, Method};

/// Builds a full POST request, a minimal GET with defaults, and shows every
/// validation error the builder reports.
fn main() {
    println!("== Builder (HttpRequest) ==");

    let post = HttpRequest::builder()
        .method(Method::Post)
        .url("https://api.example.com/orders")
        .header("Content-Type", "application/json")
        .query("dry_run", "true")
        .body(r#"{"sku":"A1","qty":2}"#)
        .timeout(Duration::from_secs(5))
        .build();
    match post {
        Ok(req) => {
            println!("build POST -> {} {}", req.method(), req.full_url());
            // Header lookup ignores case, as HTTP does.
            println!(
                "  header(\"content-type\") -> {:?}",
                req.header("content-type")
            );
            println!("  body() -> {:?}", req.body());
            println!("  timeout() -> {:?}", req.timeout());
        }
        Err(e) => println!("build POST -> error: {e}"),
    }

    // Edge case: only the URL is set; everything else takes its default.
    match HttpRequest::builder()
        .url("http://localhost/health")
        .build()
    {
        Ok(req) => println!(
            "build with url only -> {} {} (timeout {:?}, headers {})",
            req.method(),
            req.full_url(),
            req.timeout(),
            req.headers().len()
        ),
        Err(e) => println!("build with url only -> error: {e}"),
    }

    // Error paths: build() checks the whole request, so an invalid
    // combination can never escape as an HttpRequest.
    let attempts = [
        ("no url", HttpRequest::builder()),
        ("ftp url", HttpRequest::builder().url("ftp://files")),
        (
            "GET with body",
            HttpRequest::builder().url("https://x.io").body("data"),
        ),
        (
            "zero timeout",
            HttpRequest::builder()
                .url("https://x.io")
                .timeout(Duration::ZERO),
        ),
    ];
    for (label, builder) in attempts {
        match builder.build() {
            Ok(req) => println!("build {label} -> unexpected {}", req.full_url()),
            Err(e) => println!("build {label} -> error: {e}"),
        }
    }
}

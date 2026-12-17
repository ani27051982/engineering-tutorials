//! Runnable demo of the Prototype lesson: new `Document`s are copied from
//! registered templates with `deep_clone`, so no copy shares state.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example creational_prototype
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::creational::prototype::{Document, Prototype, PrototypeRegistry};

/// Contrasts a shallow `clone` (shared style) with `deep_clone` (independent
/// style), then creates documents from a registry, including a missing name.
fn main() {
    println!("== Prototype (Document) ==");

    let template = Document::new("Weekly report", "Helvetica", 11)
        .with_tag("report")
        .with_section("Summary", &["Status: green"]);
    println!(
        "template -> title {:?}, font {}, tags {:?}, sections {}",
        template.title,
        template.font(),
        template.tags,
        template.sections.len()
    );

    // `Clone` copies the Rc, so the style is shared: the classic shallow-copy bug.
    let shallow = template.clone();
    shallow.set_font("Comic Sans");
    println!(
        "shallow clone set_font(\"Comic Sans\") -> template font now {}",
        template.font()
    );
    template.set_font("Helvetica");

    // `deep_clone` gives the copy its own style.
    let deep = template.deep_clone();
    deep.set_font("Georgia");
    println!(
        "deep_clone set_font(\"Georgia\") -> copy {}, template still {}",
        deep.font(),
        template.font()
    );

    let mut registry = PrototypeRegistry::new();
    registry.register("report", template);
    registry.register(
        "memo",
        Document::new("Memo", "Courier", 10).with_tag("memo"),
    );
    println!("registry.names() -> {:?}", registry.names());

    if let Some(mut doc) = registry.create("report") {
        doc.title = "Report for week 51".to_string();
        doc.tags.push("q4".to_string());
        println!(
            "create(\"report\") then edit -> title {:?}, tags {:?}",
            doc.title, doc.tags
        );
    }
    // The stored prototype is untouched by edits to the copy.
    if let Some(original) = registry.create("report") {
        println!(
            "create(\"report\") again -> title {:?}, tags {:?}",
            original.title, original.tags
        );
    }

    // Edge case: an unknown name returns None rather than an error.
    println!(
        "create(\"invoice\") -> {}",
        match registry.create("invoice") {
            Some(d) => format!("Some({:?})", d.title),
            None => "None (no such prototype)".to_string(),
        }
    );
}

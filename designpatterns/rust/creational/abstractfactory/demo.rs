//! Runnable demo of the Abstract Factory lesson: a `WidgetFactory` makes a
//! matching family of widgets (light or dark) for a `LoginDialog`.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example creational_abstractfactory
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::creational::abstractfactory::{factory_for, themes, LoginDialog};

/// Builds the same dialog with both factories, toggles a checkbox, and shows
/// the errors for an unknown theme and a blank label.
fn main() {
    println!("== Abstract Factory (WidgetFactory) ==");
    println!("themes() -> {:?}", themes());

    for theme in themes() {
        // The dialog only sees `&dyn WidgetFactory`, so every widget it
        // creates is guaranteed to come from the same theme.
        let factory = match factory_for(theme) {
            Ok(f) => f,
            Err(e) => {
                println!("factory_for({theme:?}) -> error: {e}");
                continue;
            }
        };
        match LoginDialog::new(factory) {
            Ok(mut dialog) => {
                println!(
                    "LoginDialog::new({theme}).render() -> {:?}",
                    dialog.render()
                );
                dialog.toggle_remember();
                println!("toggle_remember(); render() -> {:?}", dialog.render());
            }
            Err(e) => println!("LoginDialog::new({theme}) -> error: {e}"),
        }
    }

    // Theme names are normalised, so user input like " Dark " still works.
    if let Ok(f) = factory_for(" Dark ") {
        if let Ok(b) = f.create_button("OK") {
            println!(
                "factory_for(\" Dark \").create_button(\"OK\") -> {}",
                b.render()
            );
        }
    }

    // Error paths.
    match factory_for("neon") {
        Ok(f) => println!("factory_for(\"neon\") -> unexpected {}", f.theme()),
        Err(e) => println!("factory_for(\"neon\") -> error: {e}"),
    }
    if let Ok(f) = factory_for("light") {
        match f.create_checkbox("   ", true) {
            Ok(c) => println!("create_checkbox(\"   \") -> unexpected {}", c.render()),
            Err(e) => println!("create_checkbox(\"   \", true) -> error: {e}"),
        }
    }
}

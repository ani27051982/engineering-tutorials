//! Runnable demo of the CQRS lesson: commands change the write model and
//! record events; a projector builds a separate read model from those events.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_cqrs
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::cqrs::{CatalogProjector, CatalogWriteModel, ProductListView};

/// Runs commands, shows the read model lagging until projected, projects
/// incrementally from a checkpoint, and shows rejected commands.
fn main() {
    println!("== CQRS ==");

    let mut write = CatalogWriteModel::new();
    let mut view = ProductListView::new();
    let projector = CatalogProjector;

    let _ = write.create_product("p1", "Mug", "kitchen", 1_200);
    let _ = write.create_product("p2", "Kettle", "kitchen", 3_500);
    let _ = write.create_product("p3", "Lamp", "living", 4_000);
    let _ = write.adjust_stock("p1", 10);
    println!("4 commands -> last_position {}", write.last_position());

    // The read side is eventually consistent: it sees nothing until projected.
    println!(
        "list_category(kitchen) before projecting -> {:?}",
        view.list_category("kitchen")
    );
    println!("lag -> {}", projector.lag(&write, &view));
    println!(
        "project() -> {} events applied",
        projector.project(&write, &mut view)
    );
    for row in view.list_category("kitchen") {
        println!(
            "  kitchen: {} {} {} in_stock {}",
            row.sku, row.name, row.price_cents, row.in_stock
        );
    }
    println!(
        "categories() -> {:?}, checkpoint {}",
        view.categories(),
        view.checkpoint()
    );

    // Only events after the checkpoint are applied next time.
    let _ = write.change_price("p1", 990);
    let _ = write.adjust_stock("p1", -10);
    println!(
        "change_price(p1, 990), adjust_stock(p1, -10) -> lag {}",
        projector.lag(&write, &view)
    );
    println!(
        "project() -> {} events applied",
        projector.project(&write, &mut view)
    );
    println!(
        "  kitchen p1 -> {:?}",
        view.list_category("kitchen")
            .into_iter()
            .find(|r| r.sku == "p1")
    );
    // Edge case: projecting again with nothing new is a no-op.
    println!(
        "project() again -> {} events applied",
        projector.project(&write, &mut view)
    );
    println!(
        "events_after(5) -> {:?}",
        write
            .events_after(5)
            .iter()
            .map(|e| e.position())
            .collect::<Vec<_>>()
    );

    // Error paths: the write model validates commands; rejected ones record no event.
    let attempts = [
        (
            "create_product(p1) again",
            write.create_product("p1", "Cup", "kitchen", 100),
        ),
        ("change_price(p9)", write.change_price("p9", 100)),
        ("adjust_stock(p2, -1)", write.adjust_stock("p2", -1)),
    ];
    for (label, r) in attempts {
        match r {
            Ok(()) => println!("{label} -> unexpected ok"),
            Err(e) => println!("{label} -> error: {e}"),
        }
    }
    println!(
        "last_position after rejected commands -> {}",
        write.last_position()
    );
}
